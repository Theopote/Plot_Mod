package com.plot.plugin.road.manager;

import com.plot.api.geometry.Vec2d;
import com.plot.core.material.MaterialMix;
import com.plot.core.geometry.shapes.PolylineShape;
import com.plot.core.model.Shape;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.*;
import com.plot.plugin.road.alignment.HorizontalAlignmentCenterlineMaterializer;
import com.plot.plugin.road.centerline.CenterlineEditResult;
import com.plot.plugin.road.centerline.CenterlineEditStatus;
import com.plot.plugin.road.centerline.RoadCenterlineEditor;
import com.plot.plugin.road.model.NetworkElevationMode;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNetworkHistory;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.RoadSegmentOrdering;
import com.plot.plugin.road.model.RoadTopologyInvariantValidator;
import com.plot.plugin.road.model.RoadTopologyMode;
import com.plot.plugin.road.model.RoadTopologyRoadSplitter;
import com.plot.plugin.road.station.RoadStationDataTransforms;
import com.plot.plugin.road.station.RoadStationDataTransforms.EdgeStationSpan;
import com.plot.plugin.road.station.RoadStationDataTransforms.SegmentGeometrySnapshot;
import com.plot.plugin.road.station.RoadStationDataTransforms.StationDataSnapshot;
import com.plot.plugin.road.station.RoadStationDataTransforms.StationRange;
import com.plot.plugin.road.station.RoadStationing;
import com.plot.plugin.road.vertical.FlatRoadJunctionConflictResolver;
import com.plot.plugin.road.vertical.RoadProfileConstraintSynchronizer;
import com.plot.plugin.road.vertical.RoadVerticalMode;
import com.plot.plugin.road.vertical.VerticalAlignmentGeometry;
import com.plot.plugin.road.vertical.VerticalAlignmentGradeSmoother;
import com.plot.plugin.road.vertical.VerticalProfileDesignRules;
import com.plot.plugin.road.model.RoadTopologyViolationKind;
import com.plot.plugin.road.model.section.BridgePierStyle;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.model.section.RoadCrossSection;
import com.plot.plugin.road.model.section.RoadsideEdgeMode;
import com.plot.plugin.road.pipeline.crosssection.ResolvedBridgeStructure;
import com.plot.core.terrain.TerrainSampler;
import com.plot.utils.PlotI18n;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 道路网络数据、选择状态与可撤销变更。
 *
 * <p>持有 live {@link RoadNetwork} 的<strong>单写者</strong>：变更应仅在 client / UI 线程通过本类进行。
 * 持久化、预览生成等若需与编辑并发，应对 {@link RoadNetwork#snapshot()} 副本操作，而非共享 live 实例。
 *
 * <p><strong>变更事务协议</strong>（一次用户编辑 = 一次 undo 快照 + 一次 {@link #getNetworkRevision()} + 一次预览失效）：
 * <ul>
 *   <li>{@link #mutateNetwork(Runnable)} — Manager 内原子编辑</li>
 *   <li>{@link #pushUndoSnapshot()} → 修改 → {@link #commitNetworkChange()} — 分步编辑（如 ImGui 拖拽）</li>
 *   <li>{@link #pushHistory()} — 快照并立即提交；ImGui {@code isItemActivated} 推历史时使用</li>
 * </ul>
 */
public final class RoadNetworkManager {
    private static final Logger LOGGER = LoggerFactory.getLogger("Plot/RoadNetwork");

    private final RoadSystemConfig config;
    private final RoadNetworkHistory history = new RoadNetworkHistory();
    private final RoadNetworkBuilder networkBuilder;
    private final RoadProjectStatus status;

    private RoadNetwork network = new RoadNetwork();
    private long networkRevision = 0L;
    private final LinkedHashSet<String> selectedEdgeIds = new LinkedHashSet<>();
    private String selectedNodeId = "";
    private String selectedCrossingId = "";
    private String lastSelectedEdgeId = "";
    /** 路网变更时回调（预览失效等），由插件装配。 */
    private Consumer<RoadChangeKind> onNetworkChanged;
    private RoadChangeKind pendingChangeKind = RoadChangeKind.GENERAL;

    /** 批量草稿对应的选择签名；不能复用 lastSelectedEdgeId。 */
    private String lastBatchSelectionKey = "";
    private final EnumSet<RoadBatchEditField> batchEditDirtyFields =
        EnumSet.noneOf(RoadBatchEditField.class);
    private int batchEditWidth = 5;
    private int batchEditLaneCount = 1;
    private MaterialMix batchEditMaterial = MaterialMix.single(com.plot.plugin.road.RoadMaterialUtils.DEFAULT_ROAD_BLOCK);
    private String batchEditSidewalkMaterial = com.plot.plugin.road.RoadMaterialUtils.DEFAULT_ROAD_BLOCK;
    private boolean batchIncludeShoulder = false;
    private int batchEditShoulderWidth = 1;
    private boolean batchIncludeSidewalk = true;
    private int batchEditSidewalkWidth = 1;
    private boolean batchIncludeBikeLane = false;
    private int batchEditBikeLaneWidth = 1;
    private boolean batchIncludeMedian = false;
    private int batchEditMedianWidth = 1;
    private int batchStreetlightSpacing = 0;
    private boolean batchLaneDividers = false;
    private CenterLineStyle batchCenterLineStyle = CenterLineStyle.NONE;
    private boolean batchCenterLineSolid = false;
    private String batchMarkingMaterial = ResolvedCrossSection.DEFAULT_MARKING_MATERIAL;
    private float batchEditMaxSlope = 10f;
    private boolean batchIncludeSlopeBatter = false;
    private boolean batchIncludeRetainingWall = false;
    private float batchFillSlopeRatio = 0f;
    private float batchCutSlopeRatio = 0f;
    private String batchFillSlopeMaterial = com.plot.plugin.road.RoadMaterialUtils.DEFAULT_ROAD_BLOCK;
    private String batchCutSlopeMaterial = "";
    private String batchRetainingWallMaterial = "minecraft:stone_bricks";
    private boolean batchGenerateBridgePillars = true;
    private double batchBridgePierSpacingBlocks = RoadParameterLimits.DEFAULT_BRIDGE_PIER_SPACING_BLOCKS;
    private String batchBridgePierMaterial = ResolvedBridgeStructure.DEFAULT_PIER_MATERIAL;
    private BridgePierStyle batchBridgePierStyle = BridgePierStyle.SINGLE;
    private int batchBridgePierDiameterBlocks = RoadParameterLimits.DEFAULT_BRIDGE_PIER_DIAMETER_BLOCKS;
    private int batchBridgePierOffsetBlocks = RoadParameterLimits.DEFAULT_BRIDGE_PIER_OFFSET_BLOCKS;
    private boolean batchIncludeBridgeGuardrail = false;
    private String batchBridgeGuardrailMaterial = ResolvedBridgeStructure.DEFAULT_GUARDRAIL_MATERIAL;
    private int batchBridgeGuardrailHeightBlocks =
        RoadParameterLimits.DEFAULT_BRIDGE_GUARDRAIL_HEIGHT_BLOCKS;
    private boolean adoptIntersectionRepairPending = false;
    private final RoadLoopSeamPickSession loopSeamPickSession = new RoadLoopSeamPickSession();
    private boolean loopSeamRemapConfirmPending = false;
    private com.plot.plugin.road.model.RoadLoopSeam pendingLoopSeamReplacement;
    private double pendingLoopSeamShift = 0.0;
    private long pendingLoopSeamNetworkRevision = -1L;
    private com.plot.plugin.road.model.RoadLoopSeam pendingLoopSeamBaseline;
    /** 统一 Y 滑条是否持有当前 {@link #hasPendingNetworkEdit()} 事务（避免误提交/取消其它编辑）。 */
    private boolean uniformElevationDragActive = false;
    /** 最近一次「推荐标高」采样结果，供纵断面面板就地展示（不刷顶栏）。 */
    private RoadUniformElevationUtils.ElevationRecommendation lastUniformElevationPreview;
    /** 统一标高操作就地反馈（启用/更新/阻断等）。 */
    private String verticalUiMessage = "";
    private RoadStatus.Severity verticalUiSeverity = RoadStatus.Severity.INFO;

    public RoadNetworkManager(RoadSystemConfig config, RoadProjectStatus status) {
        this(config, status, new RoadNetworkBuilder());
    }

    RoadNetworkManager(
            RoadSystemConfig config,
            RoadProjectStatus status,
            RoadNetworkBuilder networkBuilder) {
        this.config = config;
        this.status = status;
        this.networkBuilder = networkBuilder;
    }

    /**
     * 注册路网变更监听（预览失效等）。重复设置会覆盖。
     */
    public void setOnNetworkChanged(Consumer<RoadChangeKind> onNetworkChanged) {
        this.onNetworkChanged = onNetworkChanged;
    }

    public RoadNetwork getNetwork() {
        return network;
    }

    /** 路网拓扑/属性变更计数，供 UI 缓存失效。 */
    public long getNetworkRevision() {
        return networkRevision;
    }

    /** 最近一次认领因求交 pass 上限未完全处理时为 true，直至 reconcile 成功或再次认领。 */
    public boolean isAdoptIntersectionRepairPending() {
        return adoptIntersectionRepairPending;
    }

    public void setNetwork(RoadNetwork network) {
        abandonUniformElevationDragWithoutRestore();
        this.network = network != null ? network : new RoadNetwork();
        this.network.assertInvariants();
        refreshCrossingIntegrityState();
        notifyNetworkChanged();
    }

    public RoadNetworkHistory getHistory() {
        return history;
    }

    public RoadNetworkBuilder getNetworkBuilder() {
        return networkBuilder;
    }

    public RoadSystemConfig getConfig() {
        return config;
    }

    public LinkedHashSet<String> getSelectedEdgeIds() {
        return selectedEdgeIds;
    }

    /** 面向 UI 的逻辑道路选择；隐藏一条道路被拓扑切成许多边的实现细节。 */
    public LinkedHashSet<String> getSelectedRoadIds() {
        LinkedHashSet<String> roadIds = new LinkedHashSet<>();
        for (String edgeId : selectedEdgeIds) {
            RoadEdge edge = network.getEdge(edgeId);
            if (edge != null && edge.getRoadId() != null && !edge.getRoadId().isBlank()) {
                roadIds.add(edge.getRoadId());
            }
        }
        return roadIds;
    }

    public String getSelectedNodeId() {
        return selectedNodeId;
    }

    public RoadNode getSelectedNode() {
        if (selectedNodeId == null || selectedNodeId.isBlank()) {
            return null;
        }
        return network.getNode(selectedNodeId);
    }

    public void setSelectedNodeId(String selectedNodeId) {
        if (selectedNodeId == null || selectedNodeId.isBlank()) {
            this.selectedNodeId = "";
            return;
        }
        if (network.getNode(selectedNodeId) == null) {
            return;
        }
        this.selectedNodeId = selectedNodeId;
        selectedCrossingId = "";
        selectedEdgeIds.clear();
        lastSelectedEdgeId = "";
    }

    public void clearNodeSelection() {
        selectedNodeId = "";
    }

    public String getSelectedCrossingId() {
        return selectedCrossingId;
    }

    public com.plot.plugin.road.crossing.RoadCrossing getSelectedCrossing() {
        if (selectedCrossingId == null || selectedCrossingId.isBlank()) {
            return null;
        }
        return network.getCrossing(selectedCrossingId);
    }

    public com.plot.plugin.road.crossing.RoadStackCrossing getSelectedStackCrossing() {
        if (selectedCrossingId == null || selectedCrossingId.isBlank()) {
            return null;
        }
        return network.getStackCrossing(selectedCrossingId);
    }

    public void setSelectedCrossingId(String crossingId) {
        if (crossingId == null || crossingId.isBlank()) {
            selectedCrossingId = "";
            return;
        }
        if (network.getCrossing(crossingId) == null && network.getStackCrossing(crossingId) == null) {
            return;
        }
        selectedCrossingId = crossingId;
        selectedNodeId = "";
        selectedEdgeIds.clear();
        lastSelectedEdgeId = "";
    }

    public void clearCrossingSelection() {
        selectedCrossingId = "";
    }

    /**
     * 清空画布道路选择（路径/节点/交叉点）。用于画布空白点击取消选中。
     */
    public void clearCanvasSelection() {
        selectedEdgeIds.clear();
        lastSelectedEdgeId = "";
        selectedNodeId = "";
        selectedCrossingId = "";
    }

    public void handleCrossingSelect(String crossingId) {
        setSelectedCrossingId(crossingId);
    }

    /**
     * 选中交叉点/路口节点，并清除路径选中态。
     * 交点与路径是互斥选择：点交点不应把经过交点的道路一并选中。
     */
    public void focusIntersection(
            com.plot.plugin.road.overlay.IntersectionOverlaySource source,
            String id) {
        if (source == null || id == null || id.isBlank()) {
            return;
        }
        switch (source) {
            case CROSSING, STACK_CROSSING -> setSelectedCrossingId(id);
            case LEGACY_NODE -> {
                RoadNode node = network.getNode(id);
                if (node == null) {
                    return;
                }
                selectedNodeId = id;
                selectedCrossingId = "";
                selectedEdgeIds.clear();
                lastSelectedEdgeId = "";
            }
        }
    }

    public boolean canUndo() {
        return history.canUndo();
    }

    public boolean canRedo() {
        return history.canRedo();
    }

    /**
     * 推入撤销快照（不 bump {@link #getNetworkRevision()}）。
     * 与 {@link #commitNetworkChange()} 配对：一次用户编辑 = 一次快照 + 一次 revision。
     */
    public void pushUndoSnapshot() {
        if (history.hasStagedPush()) {
            throw new IllegalStateException("A road edit is already pending");
        }
        history.stagePush(network);
    }

    /**
     * 一次用户编辑完成：bump revision 并按变更类型通知预览层。
     */
    public void commitNetworkChange() {
        commitNetworkChange(pendingChangeKind);
    }

    public void commitNetworkChange(RoadChangeKind kind) {
        history.commitStagedPush();
        uniformElevationDragActive = false;
        RoadChangeKind effective = kind != null ? kind : RoadChangeKind.GENERAL;
        if (effective == RoadChangeKind.GEOMETRY) {
            clearStaleJunctionManualElevations();
            invalidateEditedProfilesIfGeometryChanged();
        }
        notifyNetworkChanged(effective);
        pendingChangeKind = RoadChangeKind.GENERAL;
    }

    /**
     * 几何变更后：清除 live 网上不应再参与求解的派生节点标高；
     * 用户锁定、交叉口与立交属性不受影响（与生成快照策略一致）。
     */
    public void clearStaleJunctionManualElevations() {
        com.plot.plugin.road.pipeline.profile.VerticalProfileGenerationPolicy
            .clearStaleManualJunctionLocksOnSnapshot(network);
    }

    /**
     * 路径几何变更后：使不再匹配当前路径的 EDITED 纵断面切回 AUTO（保留保存的曲线）。
     */
    public void invalidateEditedProfilesIfGeometryChanged() {
        int invalidated = 0;
        for (Road road : network.getRoads().values()) {
            if (road == null) {
                continue;
            }
            if (com.plot.plugin.road.vertical.ResolvedProfileAuthority.invalidateEditedProfileIfStale(
                    network, road)) {
                invalidated++;
            }
        }
        if (invalidated > 0) {
            setVerticalUiFeedback(
                RoadStatus.Severity.INFO,
                com.plot.utils.PlotI18n.tr(
                    "plugin.road.profile_source_invalidated_geometry",
                    invalidated));
            com.plot.plugin.road.ui.RoadPanelScopedStatus.clearFromToolbarIfPresent(status);
        }
    }

    public String verticalUiMessage() {
        return verticalUiMessage;
    }

    public RoadStatus.Severity verticalUiSeverity() {
        return verticalUiSeverity;
    }

    public boolean hasVerticalUiFeedback() {
        return verticalUiMessage != null && !verticalUiMessage.isBlank();
    }

    public void setVerticalUiFeedback(RoadStatus.Severity severity, String message) {
        verticalUiSeverity = severity != null ? severity : RoadStatus.Severity.INFO;
        verticalUiMessage = message != null ? message : "";
    }

    public void clearVerticalUiFeedback() {
        verticalUiMessage = "";
        verticalUiSeverity = RoadStatus.Severity.INFO;
    }

    /** {@link #pushUndoSnapshot()} 的语义别名。 */
    public void beginNetworkEdit() {
        beginNetworkEdit(RoadChangeKind.GENERAL);
    }

    public void beginNetworkEdit(RoadChangeKind kind) {
        pushUndoSnapshot();
        pendingChangeKind = kind != null ? kind : RoadChangeKind.GENERAL;
    }

    /** {@link #commitNetworkChange()} 的语义别名。 */
    public void finishNetworkEdit() {
        commitNetworkChange(pendingChangeKind);
    }

    /**
     * 当存在未提交的分步编辑事务时拒绝嵌套用户操作，并向状态栏输出明确警告；
     * 既有 staged 编辑状态保持完好，可继续完成或取消。
     */
    private boolean rejectIfPendingEdit(String actionLabel) {
        if (!history.hasStagedPush()) {
            return false;
        }
        String label = actionLabel != null && !actionLabel.isBlank() ? actionLabel : "操作";
        status.warning("当前正在进行道路编辑，已拒绝嵌套操作（" + label + "），请先完成或取消当前编辑");
        return true;
    }

    /**
     * 单次可撤销编辑：快照 → 修改 → 提交。
     * Manager 内原子操作应优先使用此方法。
     */
    public void mutateNetwork(Runnable mutation) {
        Objects.requireNonNull(mutation, "mutation");
        pushUndoSnapshot();
        try {
            mutation.run();
            commitNetworkChange();
        } catch (RuntimeException | Error ex) {
            abortPendingNetworkEdit();
            throw ex;
        }
    }

    /**
     * 单次可撤销编辑；失败或未变更时不提交 revision，并丢弃刚推入的撤销帧。
     */
    public <T> T mutateNetwork(Supplier<T> mutation, java.util.function.Predicate<T> commitWhen) {
        Objects.requireNonNull(mutation, "mutation");
        Objects.requireNonNull(commitWhen, "commitWhen");
        pushUndoSnapshot();
        try {
            T result = mutation.get();
            if (commitWhen.test(result)) {
                commitNetworkChange();
            } else {
                abortPendingNetworkEdit();
            }
            return result;
        } catch (RuntimeException | Error ex) {
            abortPendingNetworkEdit();
            throw ex;
        }
    }

    /** 丢弃未提交的撤销帧，并将 live 网络恢复为 mutation 前快照。 */
    private void abortPendingNetworkEdit() {
        network = history.discardStagedPush(network);
        pendingChangeKind = RoadChangeKind.GENERAL;
        network.assertInvariants();
        ensureSelectionValid();
    }

    /**
     * 推入撤销快照并立即提交 revision。
     * <p>ImGui 控件在 {@code isItemActivated} 时推历史、同一次交互内持续改值时使用。
     * 新代码优先 {@link #mutateNetwork(Runnable)} 或 {@code pushUndoSnapshot} + {@code commitNetworkChange}。
     */
    public void pushHistory() {
        pushHistory(RoadChangeKind.GENERAL);
    }

    public void pushHistory(RoadChangeKind kind) {
        if (rejectIfPendingEdit("历史记录")) {
            return;
        }
        pushUndoSnapshot();
        commitNetworkChange(kind);
    }

    public void undo() {
        if (rejectIfPendingEdit("撤销")) {
            return;
        }
        network = history.undo(network);
        network.assertInvariants();
        ensureSelectionValid();
        lastBatchSelectionKey = "";
        refreshCrossingIntegrityState();
        notifyNetworkChanged(RoadChangeKind.HISTORY);
    }

    public void redo() {
        if (rejectIfPendingEdit("重做")) {
            return;
        }
        network = history.redo(network);
        network.assertInvariants();
        ensureSelectionValid();
        lastBatchSelectionKey = "";
        refreshCrossingIntegrityState();
        notifyNetworkChanged(RoadChangeKind.HISTORY);
    }

    public void resetSelection() {
        selectedEdgeIds.clear();
        lastSelectedEdgeId = "";
        selectedNodeId = "";
        selectedCrossingId = "";
        lastBatchSelectionKey = "";
        batchEditDirtyFields.clear();
    }

    /**
     * 仅采样并推荐统一标高，不修改路网。
     * 成功结果写入 {@link #getLastUniformElevationPreview()}，由纵断面面板就地展示，不刷顶栏。
     */
    public RoadUniformElevationUtils.ElevationRecommendation previewUniformElevation(
            TerrainSampler terrain) {
        if (network.getEdges().isEmpty()) {
            lastUniformElevationPreview = null;
            setVerticalUiFeedback(
                RoadStatus.Severity.WARNING, PlotI18n.tr("plugin.road.no_edges"));
            com.plot.plugin.road.ui.RoadPanelScopedStatus.clearFromToolbarIfPresent(status);
            return null;
        }
        if (terrain == null) {
            lastUniformElevationPreview = null;
            setVerticalUiFeedback(
                RoadStatus.Severity.ERROR,
                PlotI18n.tr("plugin.road.generate_world_unavailable"));
            com.plot.plugin.road.ui.RoadPanelScopedStatus.clearFromToolbarIfPresent(status);
            return null;
        }
        RoadUniformElevationUtils.ElevationRecommendation recommendation =
            RoadUniformElevationUtils.recommendForNetwork(network, terrain, config);
        if (recommendation.sampleCount() <= 0) {
            lastUniformElevationPreview = null;
            setVerticalUiFeedback(
                RoadStatus.Severity.WARNING,
                PlotI18n.tr("plugin.road.uniform_elevation_no_samples"));
            com.plot.plugin.road.ui.RoadPanelScopedStatus.clearFromToolbarIfPresent(status);
            return null;
        }
        lastUniformElevationPreview = recommendation;
        com.plot.plugin.road.ui.RoadPanelScopedStatus.clearFromToolbarIfPresent(status);
        return recommendation;
    }

    public RoadUniformElevationUtils.ElevationRecommendation getLastUniformElevationPreview() {
        return lastUniformElevationPreview;
    }

    /**
     * 启用全网统一标高模式并写入用户指定 Y。
     */
    public void applyCustomUniformFlatElevation(int elevation) {
        if (network.getEdges().isEmpty()) {
            status.warning(PlotI18n.tr("plugin.road.no_edges"));
            return;
        }
        int clamped = (int) RoadParameterLimits.clampElevation(elevation);
        applyUniformFlatElevationAt(
            clamped,
            PlotI18n.tr("plugin.road.uniform_elevation_strategy_custom"),
            0,
            clamped);
    }

    /**
     * 写入路网级 {@link NetworkElevationMode#UNIFORM_FLAT} + Y；不改节点手动标高、不强制 maxSlope=0。
     */
    public void applyUniformFlatElevationAt(
            int elevation,
            String strategyLabel,
            int sampleCount,
            double average) {
        int clamped = (int) RoadParameterLimits.clampElevation(elevation);
        if (rejectIfPendingEdit("统一标高")) {
            return;
        }
        mutateNetwork(() -> {
            network.setElevationMode(NetworkElevationMode.UNIFORM_FLAT);
            network.setUniformElevationY(clamped);
        });

        if (sampleCount > 0) {
            setVerticalUiFeedback(
                RoadStatus.Severity.SUCCESS,
                PlotI18n.tr(
                    "plugin.road.uniform_elevation_applied",
                    clamped,
                    strategyLabel != null ? strategyLabel : "",
                    sampleCount,
                    String.format("%.1f", average)));
        } else {
            setVerticalUiFeedback(
                RoadStatus.Severity.SUCCESS,
                PlotI18n.tr("plugin.road.uniform_elevation_applied_custom", clamped));
        }
        com.plot.plugin.road.ui.RoadPanelScopedStatus.clearFromToolbarIfPresent(status);
        LOGGER.info(
            "全网统一标高模式: Y={} ({}), 样本={}, 平均={}",
            clamped,
            strategyLabel,
            sampleCount,
            average);
    }

    public void setNetworkElevationMode(NetworkElevationMode mode) {
        NetworkElevationMode next = mode != null ? mode : NetworkElevationMode.PER_ROAD;
        if (network.getElevationMode() == next) {
            return;
        }
        cancelUniformElevationYDrag();
        if (rejectIfPendingEdit("切换高程模式")) {
            return;
        }
        mutateNetwork(() -> network.setElevationMode(next));
        if (next != NetworkElevationMode.UNIFORM_FLAT) {
            lastUniformElevationPreview = null;
            clearVerticalUiFeedback();
        }
        // 立交冲突由纵断面勾选区就地提示；顶栏不再重复，并清掉历史残留。
        clearUniformFlatGradeSepWarningIfPresent();
    }

    public void setUniformElevationY(int elevation) {
        int clamped = (int) RoadParameterLimits.clampElevation(elevation);
        if (network.getUniformElevationY() == clamped) {
            return;
        }
        cancelUniformElevationYDrag();
        if (rejectIfPendingEdit("设置统一标高")) {
            return;
        }
        mutateNetwork(() -> network.setUniformElevationY(clamped));
    }

    /**
     * 拖动统一 Y 滑条：首次改值时推撤销快照，拖动过程只改 live，不重复进历史。
     * 须与 {@link #commitUniformElevationYDrag()} 配对；不窃取、也不写入其它编辑已打开的事务。
     *
     * @return {@code true} 已写入 live；{@code false} 被外事务占用而拒绝（UI 应恢复滑条显示值）
     */
    public boolean updateUniformElevationYDuringDrag(int elevation) {
        int clamped = (int) RoadParameterLimits.clampElevation(elevation);
        if (network.getUniformElevationY() == clamped) {
            return true;
        }
        if (!uniformElevationDragActive) {
            if (hasPendingNetworkEdit()) {
                return false;
            }
            beginNetworkEdit();
            uniformElevationDragActive = true;
        }
        network.setUniformElevationY(clamped);
        return true;
    }

    /** 结束统一 Y 滑条拖动：仅当本滑条持有事务时提交一次 revision / 预览失效。 */
    public void commitUniformElevationYDrag() {
        if (!uniformElevationDragActive) {
            return;
        }
        uniformElevationDragActive = false;
        if (!hasPendingNetworkEdit()) {
            return;
        }
        finishNetworkEdit();
        if (network.getElevationMode() == NetworkElevationMode.UNIFORM_FLAT) {
            setVerticalUiFeedback(
                RoadStatus.Severity.INFO,
                PlotI18n.tr(
                    "plugin.road.uniform_flat_y_updated",
                    network.getUniformElevationY()));
            com.plot.plugin.road.ui.RoadPanelScopedStatus.clearFromToolbarIfPresent(status);
        }
    }

    /** 滑条取消或中断：仅丢弃本滑条创建的草稿撤销帧。 */
    public void cancelUniformElevationYDrag() {
        if (!uniformElevationDragActive) {
            return;
        }
        uniformElevationDragActive = false;
        if (hasPendingNetworkEdit()) {
            cancelPendingNetworkEdit();
        }
    }

    public boolean hasUniformElevationYDrag() {
        return uniformElevationDragActive;
    }

    /** 路网被整体替换时：丢弃 staged 快照且不恢复 mid-drag live（即将被覆盖）。 */
    private void abandonUniformElevationDragWithoutRestore() {
        uniformElevationDragActive = false;
        if (hasPendingNetworkEdit()) {
            history.discardStagedPush(network);
        }
    }

    /**
     * 清掉顶栏立交冲突警告（冲突改由勾选区就地提示；可每帧调用以自愈旧残留）。
     */
    public void clearStaleUniformFlatGradeSepWarning() {
        clearUniformFlatGradeSepWarningIfPresent();
    }

    /** 若顶栏仍是该冲突文案则清除（文案含冲突数量，按数字归一后比对）。 */
    private void clearUniformFlatGradeSepWarningIfPresent() {
        String current = status.get();
        if (current == null || current.isBlank()) {
            return;
        }
        String probe = PlotI18n.tr("plugin.road.uniform_flat_grade_sep_conflict", 1);
        if (normalizeDigits(current).equals(normalizeDigits(probe))) {
            status.clear();
        }
    }

    private static String normalizeDigits(String text) {
        return text == null ? "" : text.replaceAll("\\d+", "#");
    }

    private void notifyNetworkChanged() {
        notifyNetworkChanged(RoadChangeKind.GENERAL);
    }

    private void notifyNetworkChanged(RoadChangeKind kind) {
        networkRevision++;
        if (onNetworkChanged != null) {
            onNetworkChanged.accept(kind);
        }
    }

    public RoadNode getSelectedJunctionNode() {
        RoadNode node = getSelectedNode();
        if (node == null || !node.isJunction()) {
            return null;
        }
        return node;
    }

    public void handleNodeSelect(String nodeId) {
        if (nodeId == null || nodeId.isBlank()) {
            return;
        }
        RoadNode node = network.getNode(nodeId);
        if (node == null) {
            return;
        }
        selectedNodeId = nodeId;
        selectedCrossingId = "";
        selectedEdgeIds.clear();
        lastSelectedEdgeId = "";
    }

    public void handleEdgeSelect(String edgeId, boolean multiSelect) {
        if (edgeId == null || edgeId.isBlank()) {
            return;
        }
        if (multiSelect) {
            if (selectedEdgeIds.contains(edgeId)) {
                selectedEdgeIds.remove(edgeId);
                if (edgeId.equals(lastSelectedEdgeId)) {
                    lastSelectedEdgeId = selectedEdgeIds.isEmpty() ? "" : selectedEdgeIds.getFirst();
                }
            } else {
                selectedEdgeIds.add(edgeId);
                lastSelectedEdgeId = edgeId;
            }
        } else {
            RoadEdge edge = network.getEdge(edgeId);
            String roadId = edge != null ? edge.getRoadId() : null;
            if (roadId != null && !roadId.isBlank()) {
                selectRoad(roadId, false);
            } else {
                selectedEdgeIds.clear();
                selectedEdgeIds.add(edgeId);
                lastSelectedEdgeId = edgeId;
            }
            selectedNodeId = "";
            selectedCrossingId = "";
        }
        ensureSelectionValid();
    }

    /**
     * 选中一条逻辑道路的全部几何段（同一 {@code roadId}）。
     */
    public void selectRoad(String roadId, boolean multiSelect) {
        if (roadId == null || roadId.isBlank()) {
            return;
        }
        Road road = network.getRoad(roadId);
        if (road == null) {
            return;
        }
        List<String> segmentIds = new ArrayList<>(road.getOrderedSegmentIds());
        segmentIds.removeIf(id -> network.getEdge(id) == null);
        if (segmentIds.isEmpty()) {
            return;
        }
        if (multiSelect) {
            boolean allSelected = selectedEdgeIds.containsAll(segmentIds);
            if (allSelected) {
                segmentIds.forEach(selectedEdgeIds::remove);
            } else {
                selectedEdgeIds.addAll(segmentIds);
                lastSelectedEdgeId = segmentIds.getFirst();
            }
        } else {
            selectedEdgeIds.clear();
            selectedEdgeIds.addAll(segmentIds);
            lastSelectedEdgeId = segmentIds.getFirst();
        }
        if (!multiSelect) {
            selectedNodeId = "";
            selectedCrossingId = "";
        }
        ensureSelectionValid();
    }

    /**
     * 移除已不存在的边选择，允许空选择（不再自动回填第一条边）。
     * 保证 {@code lastSelectedEdgeId} 始终落在当前选择集内（或为空）。
     */
    public void ensureSelectionValid() {
        selectedEdgeIds.removeIf(id -> network.getEdge(id) == null);
        if (lastSelectedEdgeId.isEmpty()
                || !selectedEdgeIds.contains(lastSelectedEdgeId)
                || network.getEdge(lastSelectedEdgeId) == null) {
            lastSelectedEdgeId = selectedEdgeIds.isEmpty() ? "" : selectedEdgeIds.getFirst();
        }
        if (selectedNodeId != null && !selectedNodeId.isBlank() && network.getNode(selectedNodeId) == null) {
            selectedNodeId = "";
        }
        if (selectedCrossingId != null && !selectedCrossingId.isBlank()
                && network.getCrossing(selectedCrossingId) == null
                && network.getStackCrossing(selectedCrossingId) == null) {
            selectedCrossingId = "";
        }
    }

    public String getPrimarySelectedEdgeId() {
        ensureSelectionValid();
        if (!lastSelectedEdgeId.isEmpty()
                && selectedEdgeIds.contains(lastSelectedEdgeId)
                && network.getEdge(lastSelectedEdgeId) != null) {
            return lastSelectedEdgeId;
        }
        if (!selectedEdgeIds.isEmpty()) {
            return selectedEdgeIds.getFirst();
        }
        return "";
    }

    public void setPrimarySelectedEdge(String edgeId) {
        if (edgeId == null || edgeId.isBlank() || network.getEdge(edgeId) == null) {
            return;
        }
        if (!selectedEdgeIds.contains(edgeId)) {
            selectedEdgeIds.add(edgeId);
        }
        lastSelectedEdgeId = edgeId;
        ensureSelectionValid();
    }

    public Road getPrimarySelectedRoad() {
        String primaryId = getPrimarySelectedEdgeId();
        if (primaryId.isBlank()) {
            return null;
        }
        RoadEdge edge = network.getEdge(primaryId);
        return edge != null ? network.getRoadForEdge(edge) : null;
    }

    public List<RoadEdge> filteredEdges(
            String searchText,
            RoadEdgeListHelper.SortMode sortMode,
            RoadEdgeListHelper.CoordFilter coordFilter) {
        return RoadEdgeListHelper.filterAndSort(
            network,
            new ArrayList<>(network.getEdges().values()),
            searchText,
            sortMode,
            coordFilter);
    }

    public void selectAllEdges() {
        selectedEdgeIds.clear();
        selectedEdgeIds.addAll(network.getEdges().keySet());
        selectedNodeId = "";
        selectedCrossingId = "";
        lastSelectedEdgeId = selectedEdgeIds.isEmpty() ? "" : selectedEdgeIds.getFirst();
        ensureSelectionValid();
    }

    public void clearEdgeSelection() {
        selectedEdgeIds.clear();
        lastSelectedEdgeId = "";
        // 允许真正清空选择，不强制回填
    }

    public void deleteEdge(String edgeId) {
        if (edgeId == null || edgeId.isEmpty()) {
            return;
        }
        if (rejectIfPendingEdit("删除分段")) {
            return;
        }
        RoadEdge preview = network.getEdge(edgeId);
        if (preview == null) {
            return;
        }
        String previewRoadId = preview.getRoadId();
        Road previewRoad = previewRoadId != null ? network.getRoad(previewRoadId) : null;
        // W04: LOOP + along-track data — refuse until Phase 2.4 seam/station migration.
        if (previewRoad != null
                && previewRoad.getTopologyMode() == RoadTopologyMode.LOOP
                && network.hasProtectedAlongTrackData(previewRoad)) {
            status.warning(PlotI18n.tr("plugin.road.edit_along_track_protected"));
            return;
        }
        Boolean ok = mutateNetwork(
            () -> {
                RoadEdge edge = network.getEdge(edgeId);
                if (edge == null) {
                    return Boolean.FALSE;
                }
                String roadId = edge.getRoadId();
                Road roadBefore = roadId != null ? network.getRoad(roadId) : null;
                SegmentGeometrySnapshot before = SegmentGeometrySnapshot.capture(network, edgeId);
                if (roadBefore != null && network.hasProtectedAlongTrackData(roadBefore)
                        && before == null) {
                    // Canonical capture failed with along-track data — refuse.
                    return Boolean.FALSE;
                }
                StationDataSnapshot stationSnapshot = roadBefore != null
                    ? StationDataSnapshot.capture(roadBefore)
                    : null;
                boolean priorEditedValid = roadBefore != null
                    && com.plot.plugin.road.vertical.ResolvedProfileAuthority
                        .hasValidEditedProfile(network, roadBefore);
                List<EdgeStationSpan> edgeSpansBefore = captureEdgeStationSpans(roadBefore);
                if (roadBefore != null && network.hasProtectedAlongTrackData(roadBefore)
                        && edgeSpansBefore.isEmpty()) {
                    return Boolean.FALSE;
                }
                var vaCap = roadBefore != null
                    ? RoadStationDataTransforms.captureVaPhysicalAnchors(network, roadBefore)
                    : RoadStationDataTransforms.VaAnchorCapture.none();
                if (vaCap.failed()) {
                    return Boolean.FALSE;
                }
                var alongCap = roadBefore != null
                    ? RoadStationDataTransforms.captureAlongTrackPhysicalAnchors(
                        network, roadBefore, List.of(), config)
                    : RoadStationDataTransforms.AlongTrackAnchorCapture.none();
                if (alongCap.failed()) {
                    return Boolean.FALSE;
                }
                var crossingCapture = roadId != null
                    ? com.plot.plugin.road.crossing.RoadCrossingOwnershipMigrator.captureForRoads(
                        network, java.util.Set.of(roadId))
                    : null;
                network.removeEdge(edgeId);
                // Selection updated only after successful commit — abort restores prior selection.
                if (!remapVerticalDataAfterEdgeDeletion(
                        roadId,
                        before,
                        stationSnapshot,
                        edgeSpansBefore,
                        priorEditedValid,
                        vaCap,
                        alongCap)) {
                    return Boolean.FALSE;
                }
                if (crossingCapture != null) {
                    var apply = com.plot.plugin.road.crossing.RoadCrossingOwnershipMigrator.reapply(
                        network, crossingCapture, java.util.Set.of(edgeId));
                    if (apply.isPending()) {
                        return Boolean.FALSE;
                    }
                }
                return Boolean.TRUE;
            },
            Boolean.TRUE::equals);
        if (Boolean.TRUE.equals(ok)) {
            selectedEdgeIds.remove(edgeId);
            if (edgeId.equals(lastSelectedEdgeId)) {
                lastSelectedEdgeId = getPrimarySelectedEdgeId();
            }
            ensureSelectionValid();
        } else {
            status.warning(PlotI18n.tr("plugin.road.edit_crossing_migration_failed"));
        }
    }

    /**
     * After a segment is removed, keep VA/VCS/facilities aligned with surviving geometry.
     * @return false when migration cannot be completed losslessly (caller must abort).
     */
    private boolean remapVerticalDataAfterEdgeDeletion(
            String roadId,
            SegmentGeometrySnapshot before,
            StationDataSnapshot stationSnapshot,
            List<EdgeStationSpan> edgeSpansBefore,
            boolean priorEditedValid,
            RoadStationDataTransforms.VaAnchorCapture vaCap,
            RoadStationDataTransforms.AlongTrackAnchorCapture alongCap) {
        if (roadId == null || roadId.isBlank()) {
            return true;
        }
        Road road = network.getRoad(roadId);
        if (road == null) {
            return true;
        }
        var violations = RoadTopologyInvariantValidator.validateRoad(network, road);
        boolean disconnectedOrBranching = violations.stream().anyMatch(v ->
            v.kind() == RoadTopologyViolationKind.ROAD_DISCONNECTED
                || v.kind() == RoadTopologyViolationKind.ROAD_BRANCHING);
        boolean loopOpen = violations.stream().anyMatch(v ->
            v.kind() == RoadTopologyViolationKind.ROAD_LOOP_OPEN);
        if (disconnectedOrBranching) {
            // Clear only after we know we will restore from pre-delete spans; restore must succeed.
            road.setVerticalAlignment(null);
            road.setVariableCrossSections(null);
            road.setStationFacilities(null);
            if (stationSnapshot != null && stationSnapshot.hadHorizontalAlignment()) {
                road.setHorizontalAlignment(null);
            }
            var repair = RoadTopologyRoadSplitter.repairRoad(network, road);
            if (repair.migrationFailed()) {
                return false;
            }
            for (Road surviving : network.getRoads().values()) {
                RoadTopologyRoadSplitter.demoteOpenLoopToLinear(network, surviving);
            }
            if (!applyCapturedStationDataToSurvivingRoads(
                    stationSnapshot,
                    before != null ? before.totalLengthBefore() : 0.0,
                    edgeSpansBefore)) {
                return false;
            }
            if (!rebindAllSurvivingDesignEntriesFromSpans(edgeSpansBefore)) {
                return false;
            }
            if (!verifySurvivingRoadsAfterDelete(
                    edgeSpansBefore, stationSnapshot, vaCap, alongCap)) {
                return false;
            }
            return rebindEditedOnSurvivingRoads(priorEditedValid, edgeSpansBefore);
        }
        if (loopOpen) {
            RoadTopologyRoadSplitter.demoteOpenLoopToLinear(network, road);
        }
        if (before == null || stationSnapshot == null || !stationSnapshot.hasPhase2Data()) {
            if (before != null) {
                double deletedStart = before.rangeStart();
                double deletedEnd = before.rangeStart() + before.oldSegmentLength();
                double total = before.totalLengthBefore();
                boolean headDelete = deletedStart <= 1e-6;
                boolean tailDelete = deletedEnd >= total - 1e-6;
                if (headDelete || tailDelete) {
                    double keepStart = headDelete ? deletedEnd : 0.0;
                    double keepEnd = headDelete ? total : deletedStart;
                    if (!rebindDesignEntryAfterEdgeDeletion(
                            road, edgeSpansBefore, keepStart, keepEnd)) {
                        return false;
                    }
                } else if (!rebindAllSurvivingDesignEntriesFromSpans(edgeSpansBefore)) {
                    return false;
                }
            }
            return RoadStationDataTransforms.rebindEditedProfileAfterFinalGeometry(
                network, road, priorEditedValid);
        }
        double deletedStart = before.rangeStart();
        double deletedEnd = before.rangeStart() + before.oldSegmentLength();
        double total = before.totalLengthBefore();
        boolean headDelete = deletedStart <= 1e-6;
        boolean tailDelete = deletedEnd >= total - 1e-6;
        if (headDelete || tailDelete) {
            double keepStart = headDelete ? deletedEnd : 0.0;
            double keepEnd = headDelete ? total : deletedStart;
            if (keepEnd > keepStart + 1e-6) {
                var result = stationSnapshot.applyRangeTo(
                    road, total, new StationRange(keepStart, keepEnd), config);
                if (!result.isSuccess()) {
                    return false;
                }
                if (stationSnapshot.hadHorizontalAlignment()) {
                    var extracted = extractHaForKeptRange(
                        stationSnapshot, edgeSpansBefore, keepStart, keepEnd);
                    if (extracted.isEmpty()) {
                        return false;
                    }
                    road.setHorizontalAlignment(extracted.get());
                }
            } else {
                road.setVerticalAlignment(null);
                road.setVariableCrossSections(null);
                road.setStationFacilities(null);
                if (stationSnapshot.hadHorizontalAlignment()) {
                    road.setHorizontalAlignment(null);
                }
            }
            // Head/tail delete invalidates prior design entry — rebind from pre-delete walk (S01).
            if (!rebindDesignEntryAfterEdgeDeletion(road, edgeSpansBefore, keepStart, keepEnd)) {
                return false;
            }
            RoadTopologyInvariantValidator.syncStorageOrderIfMaintainable(network, road);
            if (stationSnapshot.hadHorizontalAlignment()) {
                var map = RoadStationing.domainMap(network, road);
                if (map == null || !map.isReliable()) {
                    return false;
                }
            }
            if (!verifyRetainedPhysicsAfterDelete(
                    road, edgeSpansBefore, keepStart, keepEnd, vaCap, alongCap,
                    stationSnapshot != null && stationSnapshot.hadHorizontalAlignment())) {
                return false;
            }
            return RoadStationDataTransforms.rebindEditedProfileAfterFinalGeometry(
                network, road, priorEditedValid);
        } else {
            // Middle delete without disconnect is unexpected; refuse rather than leave stale HA.
            if (stationSnapshot.hadHorizontalAlignment()) {
                return false;
            }
            try {
                RoadStationDataTransforms.rescaleAfterGeometryEdit(
                    road,
                    before.rangeStart(),
                    before.oldSegmentLength(),
                    0.0,
                    before.totalLengthBefore());
            } catch (com.plot.plugin.road.station.StationMigrationRefuseException refused) {
                return false;
            }
        }
        RoadTopologyInvariantValidator.syncStorageOrderIfMaintainable(network, road);
        if (stationSnapshot.hadHorizontalAlignment()) {
            var map = RoadStationing.domainMap(network, road);
            if (map == null || !map.isReliable()) {
                return false;
            }
        }
        return RoadStationDataTransforms.rebindEditedProfileAfterFinalGeometry(
            network, road, priorEditedValid);
    }

    /**
     * Bind design entry from the earliest surviving pre-delete design span (S01).
     * Never uses Edge storage start or HA-origin proximity.
     */
    private boolean rebindDesignEntryAfterEdgeDeletion(
            Road road,
            List<EdgeStationSpan> edgeSpansBefore,
            double keepStart,
            double keepEnd) {
        if (road == null) {
            return true;
        }
        EdgeStationSpan firstKeep = firstSurvivingSpanInRange(edgeSpansBefore, keepStart, keepEnd);
        if (firstKeep == null || !firstKeep.hasDesignEndpoints()) {
            return false;
        }
        if (network.getEdge(firstKeep.edgeId()) == null
                || network.getNode(firstKeep.entryNodeId()) == null) {
            return false;
        }
        road.setDesignEntryEdgeId(firstKeep.edgeId());
        road.setDesignEntryNodeId(firstKeep.entryNodeId());
        return designEntryMatchesWalkStart(road, firstKeep);
    }

    private EdgeStationSpan firstSurvivingSpanInRange(
            List<EdgeStationSpan> edgeSpansBefore,
            double keepStart,
            double keepEnd) {
        EdgeStationSpan firstKeep = null;
        if (edgeSpansBefore == null) {
            return null;
        }
        for (EdgeStationSpan span : edgeSpansBefore) {
            if (span == null || !span.isValid()) {
                continue;
            }
            if (span.end() <= keepStart + 1e-6 || span.start() >= keepEnd - 1e-6) {
                continue;
            }
            if (network.getEdge(span.edgeId()) == null) {
                continue;
            }
            if (firstKeep == null || span.start() < firstKeep.start() - 1e-9
                    || (Math.abs(span.start() - firstKeep.start()) <= 1e-9
                        && span.sliceIndex() < firstKeep.sliceIndex())) {
                firstKeep = span;
            }
        }
        return firstKeep;
    }

    /** True when design entry matches the span entry and walk stations increase from there. */
    private boolean designEntryMatchesWalkStart(Road road, EdgeStationSpan expectedFirst) {
        if (road == null || expectedFirst == null) {
            return false;
        }
        if (!expectedFirst.edgeId().equals(road.getDesignEntryEdgeId())
                || !expectedFirst.entryNodeId().equals(road.getDesignEntryNodeId())) {
            return false;
        }
        var walk = RoadStationing.orientedSegments(network, road);
        if (walk.isEmpty()) {
            return false;
        }
        var first = walk.getFirst();
        if (!expectedFirst.edgeId().equals(first.edgeId())
                || !expectedFirst.entryNodeId().equals(first.entryNodeId())) {
            return false;
        }
        double prevEnd = Double.NEGATIVE_INFINITY;
        for (var segment : walk) {
            if (!(segment.endStation() > segment.startStation() + 1e-9)
                    || !(segment.startStation() >= prevEnd - 1e-6)) {
                return false;
            }
            prevEnd = segment.endStation();
        }
        return true;
    }

    private java.util.Optional<com.plot.plugin.road.alignment.RoadHorizontalAlignment>
            extractHaForKeptRange(
                StationDataSnapshot snapshot,
                List<EdgeStationSpan> edgeSpansBefore,
                double keepStart,
                double keepEnd) {
        if (snapshot == null || !snapshot.hadHorizontalAlignment()) {
            return java.util.Optional.empty();
        }
        double nStart = Double.NaN;
        double nEnd = Double.NaN;
        if (edgeSpansBefore != null) {
            for (EdgeStationSpan span : edgeSpansBefore) {
                if (span == null || !span.hasNativeRange()) {
                    continue;
                }
                if (Math.abs(span.start() - keepStart) <= 1e-6) {
                    nStart = span.nativeStart();
                }
                if (Math.abs(span.end() - keepEnd) <= 1e-6) {
                    nEnd = span.nativeEnd();
                }
            }
        }
        if (Double.isFinite(nStart) && Double.isFinite(nEnd)) {
            return RoadStationDataTransforms.extractHaNativeRange(
                snapshot.horizontalAlignment(), nStart, nEnd);
        }
        return java.util.Optional.empty();
    }

    private boolean verifySurvivingRoadsAfterDelete(
            List<EdgeStationSpan> edgeSpansBefore,
            StationDataSnapshot stationSnapshot,
            RoadStationDataTransforms.VaAnchorCapture vaCap,
            RoadStationDataTransforms.AlongTrackAnchorCapture alongCap) {
        if (edgeSpansBefore == null || edgeSpansBefore.isEmpty()) {
            return true;
        }
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        for (EdgeStationSpan span : edgeSpansBefore) {
            if (span == null || span.edgeId() == null) {
                continue;
            }
            RoadEdge edge = network.getEdge(span.edgeId());
            if (edge == null || edge.getRoadId() == null || !seen.add(edge.getRoadId())) {
                continue;
            }
            Road surviving = network.getRoad(edge.getRoadId());
            if (surviving == null) {
                continue;
            }
            HashSet<String> roadEdgeIds = new HashSet<>(surviving.getOrderedSegmentIds());
            double keepStart = Double.POSITIVE_INFINITY;
            double keepEnd = Double.NEGATIVE_INFINITY;
            for (EdgeStationSpan candidate : edgeSpansBefore) {
                if (candidate == null || !candidate.isValid()
                        || !roadEdgeIds.contains(candidate.edgeId())) {
                    continue;
                }
                keepStart = Math.min(keepStart, candidate.start());
                keepEnd = Math.max(keepEnd, candidate.end());
            }
            if (!(keepEnd > keepStart + 1e-6)) {
                return false;
            }
            boolean requireHa = stationSnapshot != null && stationSnapshot.hadHorizontalAlignment();
            if (!verifyRetainedPhysicsAfterDelete(
                    surviving, edgeSpansBefore, keepStart, keepEnd, vaCap, alongCap, requireHa)) {
                return false;
            }
        }
        return true;
    }

    /**
     * After final HA + design entry: verify VA/VCS/facility physics on retained edges, then
     * callers may rebind EDITED (S03).
     */
    private boolean verifyRetainedPhysicsAfterDelete(
            Road surviving,
            List<EdgeStationSpan> edgeSpansBefore,
            double keepStart,
            double keepEnd,
            RoadStationDataTransforms.VaAnchorCapture vaCap,
            RoadStationDataTransforms.AlongTrackAnchorCapture alongCap,
            boolean requireHa) {
        if (surviving == null) {
            return false;
        }
        if (requireHa) {
            if (surviving.getHorizontalAlignment() == null) {
                return false;
            }
            var map = RoadStationing.domainMap(network, surviving);
            if (map == null || !map.isReliable()) {
                return false;
            }
        }
        if (vaCap != null && !vaCap.failed() && !vaCap.anchors().isEmpty()) {
            if (!RoadStationDataTransforms.verifyVaPhysicalAnchors(
                    network, surviving, vaCap.anchors())) {
                return false;
            }
        }
        if (alongCap != null && !alongCap.failed() && !alongCap.isEmpty()) {
            var sectionOnly = RoadStationDataTransforms.AlongTrackAnchorCapture.ok(
                alongCap.sectionAnchors(), List.of());
            if (!sectionOnly.isEmpty()
                    && !RoadStationDataTransforms.verifyAlongTrackPhysicalAnchors(
                        network, surviving, sectionOnly, config)) {
                return false;
            }
            if (!alongCap.facilityIntervals().isEmpty()) {
                double length = RoadStationing.canonicalLength(network, surviving);
                var expected = RoadStationDataTransforms.clipAndShiftFacilityIntervals(
                    alongCap.facilityIntervals(), keepStart, keepEnd);
                var actual = RoadStationDataTransforms.captureFacilityIntervals(surviving, length);
                if (!RoadStationDataTransforms.facilityIntervalsEqual(expected, actual)) {
                    return false;
                }
            }
        }
        return true;
    }

    private boolean rebindEditedOnSurvivingRoads(
            boolean priorEditedValid,
            List<EdgeStationSpan> edgeSpansBefore) {
        if (edgeSpansBefore == null || edgeSpansBefore.isEmpty()) {
            return true;
        }
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        for (EdgeStationSpan span : edgeSpansBefore) {
            if (span == null || span.edgeId() == null) {
                continue;
            }
            RoadEdge edge = network.getEdge(span.edgeId());
            if (edge == null || edge.getRoadId() == null || !seen.add(edge.getRoadId())) {
                continue;
            }
            Road surviving = network.getRoad(edge.getRoadId());
            if (surviving != null
                    && !RoadStationDataTransforms.rebindEditedProfileAfterFinalGeometry(
                        network, surviving, priorEditedValid)) {
                return false;
            }
        }
        return true;
    }

    private List<EdgeStationSpan> captureEdgeStationSpans(Road road) {
        List<EdgeStationSpan> spans = new ArrayList<>();
        if (road == null) {
            return spans;
        }
        boolean hasHa = road.getHorizontalAlignment() != null
            && !road.getHorizontalAlignment().isEmpty();
        int slice = 0;
        for (var segment : RoadStationing.orientedSegments(network, road)) {
            double cStart = RoadStationing.toCanonicalChainage(
                network, road, segment.startStation());
            double cEnd = RoadStationing.toCanonicalChainage(
                network, road, segment.endStation());
            if (!Double.isFinite(cStart) || !Double.isFinite(cEnd)) {
                return List.of();
            }
            double nStart = Double.NaN;
            double nEnd = Double.NaN;
            if (hasHa) {
                nStart = com.plot.plugin.road.alignment.RoadPlanGeometry.haNativeStation(
                    network, road, cStart);
                nEnd = com.plot.plugin.road.alignment.RoadPlanGeometry.haNativeStation(
                    network, road, cEnd);
                if (!Double.isFinite(nStart) || !Double.isFinite(nEnd)) {
                    return List.of();
                }
            }
            if (segment.entryNodeId() == null || segment.entryNodeId().isBlank()
                    || segment.exitNodeId() == null || segment.exitNodeId().isBlank()) {
                return List.of();
            }
            spans.add(new EdgeStationSpan(
                segment.edgeId(),
                cStart,
                cEnd,
                slice++,
                nStart,
                nEnd,
                segment.entryNodeId(),
                segment.exitNodeId()));
        }
        return spans;
    }

    /** @return false when any survivor cannot be remapped losslessly. */
    private boolean applyCapturedStationDataToSurvivingRoads(
            StationDataSnapshot snapshot,
            double totalLengthBefore,
            List<EdgeStationSpan> edgeSpansBefore) {
        if (snapshot == null || !snapshot.hasPhase2Data() || totalLengthBefore <= 1e-6
                || edgeSpansBefore == null || edgeSpansBefore.isEmpty()) {
            return !snapshotHasStationEngineering(snapshot);
        }
        HashSet<String> survivingEdgeIds = new HashSet<>();
        for (EdgeStationSpan span : edgeSpansBefore) {
            if (span != null && span.edgeId() != null && network.getEdge(span.edgeId()) != null) {
                survivingEdgeIds.add(span.edgeId());
            }
        }
        LinkedHashSet<String> touchedRoadIds = new LinkedHashSet<>();
        for (String edgeId : survivingEdgeIds) {
            RoadEdge edge = network.getEdge(edgeId);
            if (edge != null && edge.getRoadId() != null) {
                touchedRoadIds.add(edge.getRoadId());
            }
        }
        for (String survivingRoadId : touchedRoadIds) {
            Road surviving = network.getRoad(survivingRoadId);
            if (surviving == null) {
                continue;
            }
            HashSet<String> roadEdgeIds = new HashSet<>(surviving.getOrderedSegmentIds());
            List<EdgeStationSpan> roadSpans = new ArrayList<>();
            for (EdgeStationSpan span : edgeSpansBefore) {
                if (span != null && span.isValid() && roadEdgeIds.contains(span.edgeId())) {
                    roadSpans.add(span);
                }
            }
            roadSpans.sort(java.util.Comparator.comparingInt(EdgeStationSpan::sliceIndex));
            List<StationRange> contiguous = new ArrayList<>();
            double runStart = Double.NaN;
            double runEnd = Double.NaN;
            for (EdgeStationSpan span : roadSpans) {
                if (Double.isNaN(runStart)) {
                    runStart = span.start();
                    runEnd = span.end();
                } else if (Math.abs(span.start() - runEnd) <= 1e-6) {
                    runEnd = span.end();
                } else {
                    contiguous.add(new StationRange(runStart, runEnd));
                    runStart = span.start();
                    runEnd = span.end();
                }
            }
            if (!Double.isNaN(runStart)) {
                contiguous.add(new StationRange(runStart, runEnd));
            }
            if (contiguous.size() != 1) {
                return false;
            }
            StationRange range = contiguous.getFirst();
            var result = snapshot.applyRangeTo(
                surviving, totalLengthBefore, range, config);
            if (!result.isSuccess()) {
                return false;
            }
            if (snapshot.hadHorizontalAlignment()) {
                double nStart = Double.NaN;
                double nEnd = Double.NaN;
                for (EdgeStationSpan span : roadSpans) {
                    if (span == null || !span.hasNativeRange()) {
                        continue;
                    }
                    if (Math.abs(span.start() - range.start()) <= 1e-6) {
                        nStart = span.nativeStart();
                    }
                    if (Math.abs(span.end() - range.end()) <= 1e-6) {
                        nEnd = span.nativeEnd();
                    }
                }
                var extracted = RoadStationDataTransforms.extractHaNativeRange(
                    snapshot.horizontalAlignment(), nStart, nEnd);
                if (extracted.isEmpty()) {
                    return false;
                }
                surviving.setHorizontalAlignment(extracted.get());
            }
        }
        return true;
    }

    /**
     * Rebind every surviving road from the earliest pre-delete design span still on that road (S01).
     */
    private boolean rebindAllSurvivingDesignEntriesFromSpans(List<EdgeStationSpan> edgeSpansBefore) {
        if (edgeSpansBefore == null || edgeSpansBefore.isEmpty()) {
            return false;
        }
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        for (EdgeStationSpan span : edgeSpansBefore) {
            if (span == null || span.edgeId() == null) {
                continue;
            }
            RoadEdge edge = network.getEdge(span.edgeId());
            if (edge == null || edge.getRoadId() == null || !seen.add(edge.getRoadId())) {
                continue;
            }
            Road surviving = network.getRoad(edge.getRoadId());
            if (surviving == null) {
                return false;
            }
            List<EdgeStationSpan> roadSpans = new ArrayList<>();
            HashSet<String> roadEdgeIds = new HashSet<>(surviving.getOrderedSegmentIds());
            for (EdgeStationSpan candidate : edgeSpansBefore) {
                if (candidate != null && candidate.isValid()
                        && roadEdgeIds.contains(candidate.edgeId())) {
                    roadSpans.add(candidate);
                }
            }
            roadSpans.sort(java.util.Comparator.comparingInt(EdgeStationSpan::sliceIndex));
            EdgeStationSpan first = roadSpans.isEmpty() ? null : roadSpans.getFirst();
            if (first == null || !first.hasDesignEndpoints()) {
                return false;
            }
            if (network.getEdge(first.edgeId()) == null
                    || network.getNode(first.entryNodeId()) == null) {
                return false;
            }
            surviving.setDesignEntryEdgeId(first.edgeId());
            surviving.setDesignEntryNodeId(first.entryNodeId());
            RoadTopologyInvariantValidator.syncStorageOrderIfMaintainable(network, surviving);
            if (!designEntryMatchesWalkStart(surviving, first)) {
                return false;
            }
        }
        return !seen.isEmpty();
    }

    private static boolean snapshotHasStationEngineering(StationDataSnapshot snapshot) {
        return snapshot != null && (snapshot.verticalAlignment() != null
            || snapshot.variableCrossSections() != null
            || snapshot.stationFacilities() != null);
    }

    public void deleteRoad(String roadId) {
        if (roadId == null || roadId.isBlank()) {
            return;
        }
        if (rejectIfPendingEdit("删除道路")) {
            return;
        }
        mutateNetwork(() -> {
            Road road = network.getRoad(roadId);
            List<String> edgeIds = road != null ? new ArrayList<>(road.getOrderedSegmentIds()) : List.of();
            network.removeRoad(roadId);
            selectedEdgeIds.removeIf(edgeIds::contains);
            if (edgeIds.contains(lastSelectedEdgeId)) {
                lastSelectedEdgeId = "";
            }
            ensureSelectionValid();
            // Geometry gone → drop orphan RoadCrossing markers from the registry/overlay.
            reconcileCrossingsInPlace();
        });
    }

    /**
     * 删除单个几何分段（拓扑移除）；若所属 Road 无剩余分段则一并移除 Road。
     */
    public void deleteSegment(String edgeId) {
        deleteEdge(edgeId);
    }

    /**
     * 在指定分段前断开逻辑道路，后续分段划入新 Road。
     *
     * @return 新 Road id；失败时 null
     */
    public String splitRoadBeforeSegment(String roadId, String segmentEdgeId) {
        if (roadId == null || roadId.isBlank() || segmentEdgeId == null || segmentEdgeId.isBlank()) {
            return null;
        }
        Road road = network.getRoad(roadId);
        if (road == null) {
            return null;
        }
        List<String> segmentIds = RoadSegmentOrdering.orderedSegmentIds(network, road);
        int index = segmentIds.indexOf(segmentEdgeId);
        if (index <= 0) {
            return null;
        }
        if (rejectIfPendingEdit("拆分道路")) {
            return null;
        }
        pushUndoSnapshot();
        try {
            String newRoadId = network.splitRoadBeforeSegment(roadId, segmentEdgeId, config);
            boolean migrationFailed = network.consumeCrossingMigrationFailure();
            if (newRoadId == null || migrationFailed) {
                abortPendingNetworkEdit();
                Road stillThere = network.getRoad(roadId);
                if (stillThere != null
                        && stillThere.getTopologyMode() == RoadTopologyMode.LOOP
                        && network.hasProtectedAlongTrackData(stillThere)) {
                    status.warning(PlotI18n.tr("plugin.road.edit_along_track_protected"));
                } else {
                    status.warning(PlotI18n.tr("plugin.road.edit_crossing_migration_failed"));
                }
                return null;
            }
            // Crossing ownership already reapplied on the working copy before adopt.
            commitNetworkChange();
            return newRoadId;
        } catch (RuntimeException | Error ex) {
            if (hasPendingNetworkEdit()) abortPendingNetworkEdit();
            throw ex;
        }
    }

    /**
     * Logical merge with one undo frame: model merge + crossing migration + reconcile observe.
     */
    public String mergeRoadTailIntoHead(String headRoadId, String tailRoadId) {
        if (headRoadId == null || tailRoadId == null || headRoadId.equals(tailRoadId)) {
            return null;
        }
        Road headBefore = network.getRoad(headRoadId);
        Road tailBefore = network.getRoad(tailRoadId);
        if (headBefore == null || tailBefore == null) {
            return null;
        }
        boolean alongProtected = network.hasProtectedAlongTrackData(headBefore)
            || network.hasProtectedAlongTrackData(tailBefore);
        if (rejectIfPendingEdit("合并道路")) {
            return null;
        }
        pushUndoSnapshot();
        try {
            String mergedId = network.mergeRoadTailIntoHead(headRoadId, tailRoadId, config);
            boolean migrationFailed = network.consumeCrossingMigrationFailure();
            if (mergedId == null || migrationFailed) {
                abortPendingNetworkEdit();
                if (alongProtected) {
                    status.warning(PlotI18n.tr("plugin.road.edit_along_track_protected"));
                } else {
                    status.warning(PlotI18n.tr("plugin.road.edit_crossing_migration_failed"));
                }
                return null;
            }
            commitNetworkChange();
            return mergedId;
        } catch (RuntimeException | Error ex) {
            if (hasPendingNetworkEdit()) abortPendingNetworkEdit();
            throw ex;
        }
    }

    public CenterlineEditResult insertPiAtLocalDistance(String edgeId, double localDistance) {
        if (edgeId == null || edgeId.isBlank()) {
            return CenterlineEditResult.failure(CenterlineEditStatus.EDGE_NOT_FOUND);
        }
        return mutateCenterlineGeometry(
            () -> RoadCenterlineEditor.insertPiAtLocalDistance(network, edgeId, localDistance));
    }

    public CenterlineEditResult splitEdgeAtLocalDistance(String edgeId, double localDistance) {
        if (edgeId == null || edgeId.isBlank()) {
            return CenterlineEditResult.failure(CenterlineEditStatus.EDGE_NOT_FOUND);
        }
        if (rejectIfPendingEdit("拆分分段")) {
            return CenterlineEditResult.failure(CenterlineEditStatus.EDIT_IN_PROGRESS);
        }
        // Crossing lineage applied inside splitAtLocalDistance — no observeReconcileInPlace.
        return mutateNetworkWithKind(
            () -> {
                CenterlineEditResult result =
                    RoadCenterlineEditor.splitAtLocalDistance(network, edgeId, localDistance);
                if (result.isSuccess() && result.secondEdgeId() != null) {
                    setPrimarySelectedEdge(result.secondEdgeId());
                }
                return result;
            },
            CenterlineEditResult::isSuccess,
            RoadChangeKind.GEOMETRY);
    }

    public CenterlineEditResult filletCenterlineVertex(String edgeId, int vertexIndex, double radius) {
        return mutateCenterlineGeometry(
            () -> RoadCenterlineEditor.filletVertex(network, edgeId, vertexIndex, radius));
    }

    public CenterlineEditResult removePiAtVertex(String edgeId, int vertexIndex) {
        if (edgeId == null || edgeId.isBlank()) {
            return CenterlineEditResult.failure(CenterlineEditStatus.EDGE_NOT_FOUND);
        }
        return mutateCenterlineGeometry(
            () -> RoadCenterlineEditor.removePiAtVertex(network, edgeId, vertexIndex));
    }

    public CenterlineEditResult mergeSegmentsAtNode(String nodeId) {
        if (rejectIfPendingEdit("合并分段")) {
            return CenterlineEditResult.failure(CenterlineEditStatus.EDIT_IN_PROGRESS);
        }
        // GENERAL (not GEOMETRY): length-preserving merge must not invalidate EDITED via
        // edge-id geometry hash churn; Crossing lineage is applied inside mergeThroughNode.
        return mutateNetwork(
            () -> {
                CenterlineEditResult result = RoadCenterlineEditor.mergeThroughNode(network, nodeId);
                if (result.isSuccess() && result.mergedEdgeId() != null) {
                    setPrimarySelectedEdge(result.mergedEdgeId());
                }
                return result;
            },
            result -> result.isSuccess() && result.mergedEdgeId() != null);
    }

    public CenterlineEditResult reverseEdge(String edgeId) {
        return mutateCenterlineGeometry(
            () -> RoadCenterlineEditor.reverseEdge(network, edgeId));
    }

    public CenterlineEditResult reverseRoad(Road road) {
        if (road == null) {
            return CenterlineEditResult.failure(CenterlineEditStatus.ROAD_NOT_FOUND);
        }
        return mutateCenterlineGeometry(
            () -> RoadCenterlineEditor.reverseRoad(network, road));
    }

    private CenterlineEditResult mutateCenterlineGeometry(
            java.util.function.Supplier<CenterlineEditResult> mutation) {
        if (rejectIfPendingEdit("编辑中心线")) {
            return CenterlineEditResult.failure(CenterlineEditStatus.EDIT_IN_PROGRESS);
        }
        return mutateNetworkWithKind(
            () -> {
                CenterlineEditResult result = mutation.get();
                if (result.isSuccess()) {
                    observeReconcileInPlace();
                }
                return result;
            },
            CenterlineEditResult::isSuccess,
            RoadChangeKind.GEOMETRY);
    }

    private <T> T mutateNetworkWithKind(
            Supplier<T> mutation,
            java.util.function.Predicate<T> commitWhen,
            RoadChangeKind kind) {
        Objects.requireNonNull(mutation, "mutation");
        Objects.requireNonNull(commitWhen, "commitWhen");
        pushUndoSnapshot();
        pendingChangeKind = kind != null ? kind : RoadChangeKind.GENERAL;
        try {
            T result = mutation.get();
            if (commitWhen.test(result)) {
                commitNetworkChange(kind);
            } else {
                cancelPendingNetworkEdit();
            }
            return result;
        } catch (RuntimeException | Error ex) {
            abortPendingNetworkEdit();
            throw ex;
        }
    }

    public CenterlineEditResult materializeHorizontalAlignment(Road road) {
        if (road == null) {
            return CenterlineEditResult.failure(CenterlineEditStatus.ROAD_NOT_FOUND);
        }
        return materializeHorizontalAlignment(road.getId());
    }

    /**
     * 将正式路网中指定道路的平面线形实体化到中心线。
     * 仅接受 live 路网中的 {@code roadId}，避免误传入工作副本 {@link Road}。
     */
    public CenterlineEditResult materializeHorizontalAlignment(String roadId) {
        if (roadId == null || roadId.isBlank()) {
            return CenterlineEditResult.failure(CenterlineEditStatus.ROAD_NOT_FOUND);
        }
        Road liveRoad = network.getRoad(roadId);
        if (liveRoad == null) {
            return CenterlineEditResult.failure(CenterlineEditStatus.ROAD_NOT_FOUND);
        }
        return mutateNetworkWithKind(
            () -> {
                CenterlineEditResult result =
                    HorizontalAlignmentCenterlineMaterializer.materialize(network, liveRoad);
                if (result.isSuccess()) {
                    observeReconcileInPlace();
                }
                return result;
            },
            CenterlineEditResult::isSuccess,
            RoadChangeKind.GEOMETRY);
    }

    /**
     * Inline crossing refresh (no extra undo frame). Returns combined result and propagates
     * incomplete/ambiguous state via {@link #adoptIntersectionRepairPending}.
     */
    IntersectionResult reconcileCrossingsInPlace() {
        com.plot.plugin.road.crossing.CrossingReconcileResult twoRoad =
            com.plot.plugin.road.crossing.RoadCrossingReconciler.reconcileCrossingsDetailed(network, com.plot.plugin.road.async.RoadPreviewCancellationToken.none(), config);
        var stacks =
            com.plot.plugin.road.crossing.RoadStackCrossingReconciler.reconcileStackCrossingsDetailed(network, config);
        RoadProfileConstraintSynchronizer.releaseStaleCrossingAnchors(network, config);
        boolean incomplete = twoRoad.result() == IntersectionResult.INCOMPLETE
            || stacks.result() == IntersectionResult.INCOMPLETE
            || twoRoad.hasAmbiguity()
            || stacks.hasAmbiguity();
        return incomplete ? IntersectionResult.INCOMPLETE : IntersectionResult.COMPLETE;
    }

    /** Reconcile and surface incomplete as a pending repair flag (geometry edit still commits). */
    private void observeReconcileInPlace() {
        IntersectionResult result = reconcileCrossingsInPlace();
        if (result == IntersectionResult.INCOMPLETE) {
            adoptIntersectionRepairPending = true;
            status.warning(PlotI18n.tr("plugin.road.reconcile_intersections_incomplete"));
        } else {
            adoptIntersectionRepairPending = false;
        }
    }

    /** For floating editors that mutate live after apply — same contract as in-transaction observe. */
    public void observeReconcileAfterExternalEdit() {
        observeReconcileInPlace();
    }

    /**
     * Recompute {@link #adoptIntersectionRepairPending} from the current network without mutating
     * the crossing registry (used after undo/redo/load).
     */
    public void refreshCrossingIntegrityState() {
        if (network == null) {
            adoptIntersectionRepairPending = false;
            return;
        }
        var probe = com.plot.plugin.road.crossing.RoadCrossingReconciler.probeRegistryCompleteness(network);
        // Ambiguity / INCOMPLETE must fail-closed as pending; drift alone uses hasPendingWork().
        adoptIntersectionRepairPending = probe != null
            && (probe.isIncomplete() || probe.hasPendingWork());
    }

    /** 校验一键修复：同步可维护道路的分段存储顺序。 */
    public boolean syncRoadSegmentOrder(Road road) {
        if (road == null || rejectIfPendingEdit("同步分段顺序")) {
            return false;
        }
        return mutateNetwork(
            () -> RoadTopologyInvariantValidator.syncStorageOrderIfMaintainable(network, road),
            synced -> synced);
    }

    /** 校验一键修复：平缓单条道路纵坡。 */
    public boolean smoothRoadGrade(Road road) {
        if (road == null || rejectIfPendingEdit("平缓纵坡")) {
            return false;
        }
        return mutateNetwork(
            () -> VerticalAlignmentGradeSmoother.smoothRoad(network, road, config),
            changed -> changed);
    }

    /** 校验一键修复：平缓全网超限纵坡。 */
    public int smoothAllExceedingGrades() {
        if (rejectIfPendingEdit("平缓全网纵坡")) {
            return 0;
        }
        Integer count = mutateNetwork(
            () -> VerticalAlignmentGradeSmoother.smoothAllExceeding(network, config),
            changed -> changed > 0);
        return count != null ? count : 0;
    }

    /** 校验一键修复：将过短非平路改为平路纵断面。 */
    public int makeShortRoadsFlat() {
        if (rejectIfPendingEdit("过短道路改平路")) {
            return 0;
        }
        Integer changed = mutateNetwork(
            () -> {
                int count = 0;
                for (Road candidate : network.getRoads().values()) {
                    var alignment = candidate.getVerticalAlignment();
                    if ((candidate.getVerticalMode() == RoadVerticalMode.FLAT
                            || candidate.getEffectiveProfileSource()
                                == com.plot.plugin.road.vertical.ProfileSource.EDITED)
                            && RoadStationing.isStationable(network, candidate)
                            && VerticalAlignmentGeometry.isEvaluable(alignment)
                            && !VerticalProfileDesignRules.slopeAllowed(
                                RoadStationing.canonicalLength(network, candidate))
                            && !VerticalProfileDesignRules.isFlat(alignment)) {
                        double length = RoadStationing.canonicalLength(network, candidate);
                        double elevation = alignment.getPvis().getFirst().getElevation();
                        candidate.setVerticalAlignment(
                            VerticalProfileDesignRules.flatAlignment(length, elevation));
                        candidate.setVerticalMode(RoadVerticalMode.FLAT);
                        count++;
                    }
                }
                return count;
            },
            c -> c > 0);
        return changed != null ? changed : 0;
    }

    /** 校验一键修复：平路在路口采用路口标高。 */
    public int makeRoadsFlatAtJunctionElevation() {
        if (FlatRoadJunctionConflictResolver.find(network).isEmpty()
                || rejectIfPendingEdit("统一平路路口标高")) {
            return 0;
        }
        Integer changed = mutateNetwork(
            () -> FlatRoadJunctionConflictResolver.makeRoadsFlatAtJunctionElevation(network),
            c -> c > 0);
        return changed != null ? changed : 0;
    }

    /** 校验一键修复：允许冲突平路改为有坡度。 */
    public int allowConflictingRoadsToSlope() {
        if (FlatRoadJunctionConflictResolver.find(network).isEmpty()
                || rejectIfPendingEdit("允许冲突平路设坡")) {
            return 0;
        }
        Integer changed = mutateNetwork(
            () -> FlatRoadJunctionConflictResolver.allowConflictingRoadsToSlope(network),
            c -> c > 0);
        return changed != null ? changed : 0;
    }

    public void adoptSelectedPaths(List<Shape> selectedPaths) {
        if (selectedPaths.isEmpty()) {
            return;
        }

        if (rejectIfPendingEdit("认领路径")) {
            return;
        }
        try {
            adoptPathsInTransaction(selectedPaths);
        } catch (RuntimeException | Error ex) {
            if (hasPendingNetworkEdit()) abortPendingNetworkEdit();
            throw ex;
        }
    }

    private void adoptPathsInTransaction(List<Shape> selectedPaths) {
        adoptIntersectionRepairPending = false;
        int adoptedCount = 0;
        int failedCount = 0;
        int totalJunctions = 0;
        boolean intersectionIncomplete = false;
        boolean historyPushed = false;
        selectedEdgeIds.clear();

        List<List<Vec2d>> adoptionGroups =
            RoadGeometryUtils.groupConnectedPathsForAdoption(selectedPaths);

        int duplicatePathCount = 0;
        for (List<Vec2d> pathPoints : adoptionGroups) {
            if (RoadAdoptDuplicateDetector.overlapsExistingPath(network, pathPoints)) {
                duplicatePathCount++;
            }
        }

        for (List<Vec2d> pathPoints : adoptionGroups) {
            String networkBeforeAdopt = network.toJson();
            try {
                if (!historyPushed) {
                    pushUndoSnapshot();
                    historyPushed = true;
                }
                Shape path = new PolylineShape(pathPoints, false);
                RoadNetworkBuilder.AdoptResult result =
                    networkBuilder.adoptShape(network, path, config);
                adoptedCount++;
                totalJunctions += result.junctionCount();
                if (result.intersectionResult() == IntersectionResult.INCOMPLETE) {
                    intersectionIncomplete = true;
                }
                for (RoadEdge edge : result.edges()) {
                    selectedEdgeIds.add(edge.getId());
                }
                if (!result.edges().isEmpty()) {
                    lastSelectedEdgeId = result.edges().getFirst().getId();
                }
            } catch (IllegalArgumentException | IllegalStateException e) {
                network = RoadNetwork.parseSnapshot(networkBeforeAdopt);
                failedCount++;
                LOGGER.warn("认领单条道路失败: {}", e.getMessage());
            } catch (OutOfMemoryError | StackOverflowError e) {
                network = RoadNetwork.parseSnapshot(networkBeforeAdopt);
                LOGGER.error("严重错误，停止认领: {}", e.getMessage(), e);
                throw e;
            } catch (Exception e) {
                network = RoadNetwork.parseSnapshot(networkBeforeAdopt);
                failedCount++;
                LOGGER.error("认领单条道路时发生未知错误: {}", e.getMessage(), e);
                // 如果失败率过高，停止处理
                if (failedCount > adoptedCount && failedCount > 3) {
                    LOGGER.error("失败率过高（失败{}次，成功{}次），停止认领", failedCount, adoptedCount);
                    break;
                }
            }
        }

        if (adoptedCount == 0) {
            if (historyPushed) {
                // 认领未改成功：丢弃 staged，勿 undo() 误撤上一次已提交编辑。
                abortPendingNetworkEdit();
            }
            status.error(PlotI18n.tr("plugin.road.adopt_failed"));
            return;
        }

        RoadTopologyRoadSplitter.RepairResult topologyRepair =
            RoadTopologyRoadSplitter.repairAfterAdopt(network);
        if (topologyRepair.migrationFailed()) {
            abortPendingNetworkEdit();
            status.error(PlotI18n.tr("plugin.road.edit_crossing_migration_failed"));
            return;
        }
        reconcileCrossingsInPlace();
        IntersectionProbeResult crossingProbe =
            com.plot.plugin.road.crossing.RoadCrossingReconciler.probeRegistryCompleteness(network);
        adoptIntersectionRepairPending = intersectionIncomplete || crossingProbe.hasPendingWork();
        commitNetworkChange();

        if (failedCount > 0) {
            status.warning(String.format(
                PlotI18n.tr("plugin.road.adopt_partial_success"),
                adoptedCount,
                failedCount));
        } else if (intersectionIncomplete) {
            status.warning(PlotI18n.tr("plugin.road.adopt_intersection_incomplete"));
        } else if (topologyRepair.newRoadsCreated() > 0) {
            status.success(String.format(
                PlotI18n.tr("plugin.road.adopt_success_topology_repaired"),
                adoptedCount,
                topologyRepair.sourceRoadsRepaired(),
                topologyRepair.newRoadsCreated()));
        } else if (adoptedCount > 1) {
            status.success(String.format(
                PlotI18n.tr("plugin.road.adopt_success_batch"),
                adoptedCount,
                totalJunctions));
        } else if (totalJunctions > 0) {
            status.success(String.format(
                PlotI18n.tr("plugin.road.adopt_success_junction"),
                totalJunctions));
        } else {
            status.success(PlotI18n.tr("plugin.road.adopt_success"));
        }
        if (duplicatePathCount > 0) {
            status.warning(PlotI18n.tr("plugin.road.adopt_duplicate_path_warning", duplicatePathCount));
        }
        LOGGER.info("认领道路完成: 成功 {} 条, 失败 {} 条 ({} 段边)",
            adoptedCount, failedCount, selectedEdgeIds.size());
    }

    /**
     * Re-runs intersection detection and splitting on the live network (e.g. after validation warns).
     */
    public IntersectionResult reconcileIntersections() {
        return reconcileCrossings();
    }

    /**
     * 检测并注册平面交叉关系，不修改拓扑节点/边。
     */
    public IntersectionResult reconcileCrossings() {
        if (rejectIfPendingEdit("交叉口重算")) {
            return IntersectionResult.INCOMPLETE;
        }
        pushUndoSnapshot();
        try {
            com.plot.plugin.road.crossing.CrossingReconcileResult twoRoad =
                com.plot.plugin.road.crossing.RoadCrossingReconciler.reconcileCrossingsDetailed(network, com.plot.plugin.road.async.RoadPreviewCancellationToken.none(), config);
            com.plot.plugin.road.crossing.RoadStackCrossingReconciler.StackCrossingReconcileResult stacks =
                com.plot.plugin.road.crossing.RoadStackCrossingReconciler.reconcileStackCrossingsDetailed(network, config);
            RoadProfileConstraintSynchronizer.releaseStaleCrossingAnchors(network, config);
            boolean changed = twoRoad.changed() || stacks.changed();
            boolean incomplete = twoRoad.isPending() || stacks.hasAmbiguity()
                || stacks.result() == IntersectionResult.INCOMPLETE;
            if (!changed && !incomplete) {
                abortPendingNetworkEdit();
                adoptIntersectionRepairPending = false;
                return IntersectionResult.COMPLETE;
            }
            if (!changed && incomplete) {
                abortPendingNetworkEdit();
                adoptIntersectionRepairPending = true;
                status.warning(PlotI18n.tr("plugin.road.reconcile_intersections_incomplete"));
                return IntersectionResult.INCOMPLETE;
            }
            commitNetworkChange();
            adoptIntersectionRepairPending = incomplete;
            if (incomplete) {
                status.warning(PlotI18n.tr("plugin.road.reconcile_intersections_incomplete"));
                return IntersectionResult.INCOMPLETE;
            }
            status.success(PlotI18n.tr("plugin.road.reconcile_intersections_success"));
            return IntersectionResult.COMPLETE;
        } catch (RuntimeException | Error ex) {
            if (hasPendingNetworkEdit()) abortPendingNetworkEdit();
            throw ex;
        }
    }

    public RoadLoopSeamPickSession getLoopSeamPickSession() {
        return loopSeamPickSession;
    }

    public void beginLoopSeamCanvasPick(String roadId) {
        loopSeamPickSession.begin(roadId);
        status.info(PlotI18n.tr("plugin.road.loop_seam_pick_active"));
    }

    public void cancelLoopSeamCanvasPick() {
        loopSeamPickSession.cancel();
        clearPendingLoopSeamRemap();
    }

    public boolean isLoopSeamRemapConfirmPending() {
        return loopSeamRemapConfirmPending;
    }

    public void confirmLoopSeamRemap() {
        if (!loopSeamRemapConfirmPending || pendingLoopSeamReplacement == null) {
            return;
        }
        String roadId = loopSeamPickSession.roadId();
        Road road = network.getRoad(roadId);
        if (road == null) {
            cancelLoopSeamCanvasPick();
            return;
        }
        if (pendingLoopSeamNetworkRevision != networkRevision
                || !java.util.Objects.equals(pendingLoopSeamBaseline, road.getLoopSeam())) {
            clearPendingLoopSeamRemap();
            loopSeamPickSession.cancel();
            status.warning(PlotI18n.tr("plugin.road.loop_seam_pick_failed"));
            return;
        }
        double loopLength = RoadStationing.canonicalLength(network, road);
        RoadNetwork working = network.snapshot();
        Road workingRoad = working.getRoad(roadId);
        if (workingRoad == null) {
            clearPendingLoopSeamRemap();
            loopSeamPickSession.cancel();
            status.warning(PlotI18n.tr("plugin.road.loop_seam_pick_failed"));
            return;
        }
        boolean priorEditedValid =
            com.plot.plugin.road.vertical.ResolvedProfileAuthority.hasValidEditedProfile(working, workingRoad);
        if (!RoadStationDataTransforms.rotateLoopStations(
                working, workingRoad, pendingLoopSeamShift, loopLength, config)) {
            clearPendingLoopSeamRemap();
            loopSeamPickSession.cancel();
            status.warning(PlotI18n.tr("plugin.road.loop_seam_pick_failed"));
            return;
        }
        workingRoad.setLoopSeam(pendingLoopSeamReplacement);
        if (priorEditedValid) {
            if (!com.plot.plugin.road.vertical.ResolvedProfileAuthority.markEditedProfileConfirmed(
                    working, workingRoad)) {
                clearPendingLoopSeamRemap();
                loopSeamPickSession.cancel();
                status.warning(PlotI18n.tr("plugin.road.loop_seam_pick_failed"));
                return;
            }
        } else if (workingRoad.getEffectiveProfileSource()
                == com.plot.plugin.road.vertical.ProfileSource.EDITED) {
            workingRoad.setProfileSource(com.plot.plugin.road.vertical.ProfileSource.AUTO);
        }
        if (!loopSeamMigratePhysicallySound(
                network, road, working, workingRoad, loopLength, pendingLoopSeamShift, config)) {
            clearPendingLoopSeamRemap();
            loopSeamPickSession.cancel();
            status.warning(PlotI18n.tr("plugin.road.loop_seam_pick_failed"));
            return;
        }
        if (!loopSeamCrossingIntegrityOk(network, road, working, workingRoad)) {
            clearPendingLoopSeamRemap();
            loopSeamPickSession.cancel();
            status.warning(PlotI18n.tr("plugin.road.loop_seam_pick_failed"));
            return;
        }
        if (rejectIfPendingEdit("调整闭环开口点")) {
            return;
        }
        pushUndoSnapshot();
        try {
            com.plot.plugin.road.ui.editor.CenterlineEditorApplier.applyToLive(network, working, roadId);
            com.plot.plugin.road.crossing.RoadCrossingRegistrySync.copyForRoads(
                network, working, java.util.Set.of(roadId));
            // Migrator identity is authoritative — do not run mutating reconcile after apply.
            clearPendingLoopSeamRemap();
            loopSeamPickSession.cancel();
            commitNetworkChange();
            status.success(PlotI18n.tr("plugin.road.loop_seam_updated"));
        } catch (RuntimeException | Error ex) {
            if (hasPendingNetworkEdit()) abortPendingNetworkEdit();
            throw ex;
        }
    }

    /** Pending seam shift (canonical meters) while remap confirm is open; NaN when idle. */
    public double pendingLoopSeamShiftMeters() {
        return pendingLoopSeamShift;
    }

    /**
     * Crossing / stack identity must survive migrate on the working copy before live apply.
     */
    private static boolean loopSeamCrossingIntegrityOk(
            RoadNetwork beforeNetwork,
            Road beforeRoad,
            RoadNetwork afterNetwork,
            Road afterRoad) {
        String roadId = beforeRoad.getId();
        for (com.plot.plugin.road.crossing.RoadCrossing before
                : beforeNetwork.crossingsForRoad(roadId)) {
            com.plot.plugin.road.crossing.RoadCrossing after = afterNetwork.getCrossing(before.id());
            if (after == null) {
                return false;
            }
            if (before.type() != after.type()) {
                return false;
            }
            if (!java.util.Objects.equals(before.crossingClearance(), after.crossingClearance())) {
                return false;
            }
            double beforeStation = before.stationOn(roadId);
            double afterStation = after.stationOn(roadId);
            if (!Double.isFinite(afterStation)) {
                return false;
            }
            var beforeXy = RoadStationing.pointAtStation(beforeNetwork, beforeRoad, beforeStation);
            var afterXy = RoadStationing.pointAtStation(afterNetwork, afterRoad, afterStation);
            if (beforeXy.isEmpty() || afterXy.isEmpty()
                    || beforeXy.get().distance(afterXy.get()) > 0.1) {
                return false;
            }
        }
        for (com.plot.plugin.road.crossing.RoadStackCrossing before
                : beforeNetwork.stackCrossingsForRoad(roadId)) {
            com.plot.plugin.road.crossing.RoadStackCrossing after =
                afterNetwork.getStackCrossing(before.id());
            if (after == null) {
                return false;
            }
            if (before.type() != after.type()) {
                return false;
            }
            if (!Double.isFinite(after.stationA()) || !Double.isFinite(after.stationB())) {
                return false;
            }
            if (!java.util.Objects.equals(before.crossingClearance(), after.crossingClearance())) {
                return false;
            }
            if (!java.util.Objects.equals(before.sharedElevation(), after.sharedElevation())) {
                return false;
            }
            if (!java.util.Objects.equals(before.lowerStation() != null, after.lowerStation() != null)
                    || !java.util.Objects.equals(
                        before.upperStation() != null, after.upperStation() != null)) {
                return false;
            }
            // Dual-pass identity: Edge ID + geometry-local (XY alone cannot distinguish self-cross).
            if (!stackPassIdentityEquals(beforeNetwork, beforeRoad, afterNetwork, afterRoad, before, after)) {
                return false;
            }
            if (before.position() != null && after.position() != null
                    && before.position().distance(after.position()) > 0.1) {
                return false;
            }
        }
        return afterNetwork.crossingsForRoad(roadId).size()
                == beforeNetwork.crossingsForRoad(roadId).size()
            && afterNetwork.stackCrossingsForRoad(roadId).size()
                == beforeNetwork.stackCrossingsForRoad(roadId).size();
    }

    public void declineLoopSeamRemap() {
        clearPendingLoopSeamRemap();
        loopSeamPickSession.cancel();
    }

    private void clearPendingLoopSeamRemap() {
        loopSeamRemapConfirmPending = false;
        pendingLoopSeamReplacement = null;
        pendingLoopSeamShift = 0.0;
        pendingLoopSeamNetworkRevision = -1L;
        pendingLoopSeamBaseline = null;
    }

    /**
     * 画布点击设置闭环剖面开口点；若道路已有沿程数据则进入确认流程。
     */
    public boolean tryApplyLoopSeamPick(Vec2d worldPosition) {
        if (!loopSeamPickSession.isActive() || worldPosition == null) {
            return false;
        }
        Road road = network.getRoad(loopSeamPickSession.roadId());
        if (road == null || road.getTopologyMode() != com.plot.plugin.road.model.RoadTopologyMode.LOOP) {
            cancelLoopSeamCanvasPick();
            return false;
        }
        String preferredEdge = lastSelectedEdgeId;
        if (preferredEdge != null && !preferredEdge.isBlank()
                && !road.getOrderedSegmentIds().contains(preferredEdge)) {
            preferredEdge = null;
        }
        com.plot.plugin.road.station.RoadLoopSeamService.SeamProjection projection =
            com.plot.plugin.road.station.RoadLoopSeamService.projectForPick(
                network, road, worldPosition, preferredEdge);
        if (projection == null) {
            status.warning(PlotI18n.tr("plugin.road.loop_seam_pick_failed"));
            return true;
        }
        com.plot.plugin.road.model.RoadLoopSeam replacement = com.plot.plugin.road.model.RoadLoopSeam.onSegment(
            projection.position(), projection.segmentId(), projection.geometryLocalFraction());
        boolean hasStationData = road.getVerticalAlignment() != null && road.getVerticalAlignment().pviCount() > 0
            || road.getVariableCrossSections() != null
            || road.getStationFacilities() != null && !road.getStationFacilities().isEmpty()
            || !network.crossingsForRoad(road.getId()).isEmpty()
            || !network.stackCrossingsForRoad(road.getId()).isEmpty();
        if (!hasStationData) {
            if (rejectIfPendingEdit("设置闭环开口点")) {
                return true;
            }
            pushUndoSnapshot();
            try {
                road.setLoopSeam(replacement);
                loopSeamPickSession.cancel();
                clearPendingLoopSeamRemap();
                commitNetworkChange();
                status.success(PlotI18n.tr("plugin.road.loop_seam_updated"));
                return true;
            } catch (RuntimeException | Error ex) {
                if (hasPendingNetworkEdit()) abortPendingNetworkEdit();
                throw ex;
            }
        }
        double loopLength = RoadStationing.canonicalLength(network, road);
        RoadEdge pickEdge = network.getEdge(projection.segmentId());
        if (pickEdge == null || !(pickEdge.getLength() > 0.0)) {
            status.warning(PlotI18n.tr("plugin.road.loop_seam_pick_failed"));
            return true;
        }
        double geometryLocal = projection.geometryLocalFraction() * pickEdge.getLength();
        // Shift = new seam's canonical station in the *old* stationing system.
        var newSeamStation = RoadStationing.stationAt(
            network, road, projection.segmentId(), geometryLocal);
        if (newSeamStation.isEmpty()) {
            status.warning(PlotI18n.tr("plugin.road.loop_seam_pick_failed"));
            return true;
        }
        pendingLoopSeamShift = com.plot.plugin.road.station.CyclicStationTransform.wrap(
            newSeamStation.get().chainageMeters(), loopLength);
        if (!Double.isFinite(pendingLoopSeamShift)) {
            status.warning(PlotI18n.tr("plugin.road.loop_seam_pick_failed"));
            return true;
        }
        pendingLoopSeamReplacement = replacement;
        pendingLoopSeamNetworkRevision = networkRevision;
        pendingLoopSeamBaseline = road.getLoopSeam();
        loopSeamRemapConfirmPending = true;
        return true;
    }

    /**
     * Critical-station physical equivalence: length, XY, elev, width; empty stationAt fails closed.
     */
    private static boolean stackPassIdentityEquals(
            RoadNetwork beforeNetwork,
            Road beforeRoad,
            RoadNetwork afterNetwork,
            Road afterRoad,
            com.plot.plugin.road.crossing.RoadStackCrossing before,
            com.plot.plugin.road.crossing.RoadStackCrossing after) {
        var beforeA = RoadStationing.edgeLocalDistanceAtRoadStation(
            beforeNetwork, beforeRoad, before.stationA());
        var beforeB = RoadStationing.edgeLocalDistanceAtRoadStation(
            beforeNetwork, beforeRoad, before.stationB());
        var afterA = RoadStationing.edgeLocalDistanceAtRoadStation(
            afterNetwork, afterRoad, after.stationA());
        var afterB = RoadStationing.edgeLocalDistanceAtRoadStation(
            afterNetwork, afterRoad, after.stationB());
        if (beforeA.isEmpty() || beforeB.isEmpty() || afterA.isEmpty() || afterB.isEmpty()) {
            return false;
        }
        boolean sameOrder = samePhysicalPass(beforeA.get(), afterA.get())
            && samePhysicalPass(beforeB.get(), afterB.get());
        boolean swapped = samePhysicalPass(beforeA.get(), afterB.get())
            && samePhysicalPass(beforeB.get(), afterA.get());
        if (!sameOrder && !swapped) {
            return false;
        }
        if (before.lowerStation() == null || before.upperStation() == null
                || after.lowerStation() == null || after.upperStation() == null) {
            return true;
        }
        var beforeLower = RoadStationing.edgeLocalDistanceAtRoadStation(
            beforeNetwork, beforeRoad, before.lowerStation());
        var beforeUpper = RoadStationing.edgeLocalDistanceAtRoadStation(
            beforeNetwork, beforeRoad, before.upperStation());
        var afterLower = RoadStationing.edgeLocalDistanceAtRoadStation(
            afterNetwork, afterRoad, after.lowerStation());
        var afterUpper = RoadStationing.edgeLocalDistanceAtRoadStation(
            afterNetwork, afterRoad, after.upperStation());
        if (beforeLower.isEmpty() || beforeUpper.isEmpty()
                || afterLower.isEmpty() || afterUpper.isEmpty()) {
            return false;
        }
        return samePhysicalPass(beforeLower.get(), afterLower.get())
            && samePhysicalPass(beforeUpper.get(), afterUpper.get());
    }

    private static boolean samePhysicalPass(
            com.plot.plugin.road.station.SegmentStation left,
            com.plot.plugin.road.station.SegmentStation right) {
        if (left == null || right == null) {
            return false;
        }
        return java.util.Objects.equals(left.segmentId(), right.segmentId())
            && Math.abs(left.localDistance() - right.localDistance()) <= 0.05;
    }

    private static boolean loopSeamMigratePhysicallySound(
            RoadNetwork beforeNetwork,
            Road beforeRoad,
            RoadNetwork afterNetwork,
            Road afterRoad,
            double loopLength,
            double seamShift,
            RoadSystemConfig defaults) {
        if (!(loopLength > 0.0)) {
            return false;
        }
        if (!com.plot.plugin.road.station.RoadLoopSeamService.isSeamResolvable(afterNetwork, afterRoad)) {
            return false;
        }
        double afterLength = RoadStationing.canonicalLength(afterNetwork, afterRoad);
        if (Math.abs(afterLength - loopLength) > 1e-3) {
            return false;
        }
        if (afterRoad.getVerticalAlignment() != null
                && !afterRoad.getVerticalAlignment().isEmpty()
                && !VerticalAlignmentGeometry.isEvaluable(afterRoad.getVerticalAlignment())) {
            return false;
        }
        java.util.LinkedHashSet<Double> criticalFracs = new java.util.LinkedHashSet<>();
        criticalFracs.add(0.0);
        criticalFracs.add(0.25);
        criticalFracs.add(0.5);
        criticalFracs.add(0.75);
        criticalFracs.add(1.0);
        if (beforeRoad.getVariableCrossSections() != null) {
            for (var entry : beforeRoad.getVariableCrossSections().getStations()) {
                for (String edgeId : beforeRoad.getOrderedSegmentIds()) {
                    RoadEdge edge = beforeNetwork.getEdge(edgeId);
                    if (edge == null || !(edge.getLength() > 1e-6)) {
                        continue;
                    }
                    var local = RoadStationing.edgeLocalDistanceAtRoadStation(
                        beforeNetwork, beforeRoad, entry.getStation());
                    if (local.isPresent() && local.get().segmentId().equals(edgeId)) {
                        criticalFracs.add(local.get().localDistance() / edge.getLength());
                    }
                }
            }
        }
        RoadSystemConfig resolveDefaults = defaults != null ? defaults : new RoadSystemConfig("plot");
        for (String edgeId : beforeRoad.getOrderedSegmentIds()) {
            RoadEdge edge = beforeNetwork.getEdge(edgeId);
            if (edge == null || !(edge.getLength() > 1e-6)) {
                continue;
            }
            for (double frac : criticalFracs) {
                double clampedFrac = Math.max(0.0, Math.min(1.0, frac));
                double geometryLocal = clampedFrac * edge.getLength();
                if (clampedFrac >= 1.0 - 1e-9) {
                    geometryLocal = edge.getLength();
                }
                var beforeStation = RoadStationing.stationAt(
                    beforeNetwork, beforeRoad, edgeId, geometryLocal);
                var afterStation = RoadStationing.stationAt(
                    afterNetwork, afterRoad, edgeId, geometryLocal);
                if (beforeStation.isEmpty() || afterStation.isEmpty()) {
                    return false;
                }
                var beforeXy = RoadStationing.pointAtStation(
                    beforeNetwork, beforeRoad, beforeStation.get().chainageMeters());
                var afterXy = RoadStationing.pointAtStation(
                    afterNetwork, afterRoad, afterStation.get().chainageMeters());
                if (beforeXy.isEmpty() || afterXy.isEmpty()) {
                    return false;
                }
                if (beforeXy.get().distance(afterXy.get()) > 0.05) {
                    return false;
                }
                if (beforeRoad.getVerticalAlignment() != null
                        && VerticalAlignmentGeometry.isEvaluable(beforeRoad.getVerticalAlignment())
                        && afterRoad.getVerticalAlignment() != null
                        && VerticalAlignmentGeometry.isEvaluable(afterRoad.getVerticalAlignment())) {
                    var beforeElev = VerticalAlignmentGeometry.elevationAt(
                        beforeRoad.getVerticalAlignment(), beforeStation.get().chainageMeters());
                    var afterElev = VerticalAlignmentGeometry.elevationAt(
                        afterRoad.getVerticalAlignment(), afterStation.get().chainageMeters());
                    if (beforeElev.isEmpty() || afterElev.isEmpty()) {
                        return false;
                    }
                    if (Math.abs(beforeElev.getAsDouble() - afterElev.getAsDouble()) > 1e-2) {
                        return false;
                    }
                }
                if (beforeRoad.getVariableCrossSections() != null
                        && !beforeRoad.getVariableCrossSections().isEmpty()
                        && afterRoad.getVariableCrossSections() != null) {
                    // A closed loop owns [0, length). An edge end can denote the same
                    // physical boundary as the next edge start, including a STEP change.
                    double beforeChainage = beforeStation.get().chainageMeters();
                    double afterChainage = afterStation.get().chainageMeters();
                    var beforeCs = com.plot.plugin.road.model.section.VariableCrossSectionResolver.resolve(
                        beforeNetwork, beforeRoad, beforeChainage == loopLength ? 0.0 : beforeChainage, resolveDefaults);
                    var afterCs = com.plot.plugin.road.model.section.VariableCrossSectionResolver.resolve(
                        afterNetwork, afterRoad, afterChainage == afterLength ? 0.0 : afterChainage, resolveDefaults);
                    if (!beforeCs.displayEquals(afterCs)) {
                        return false;
                    }
                }
            }
        }
        if (beforeRoad.getStationFacilities() != null && !beforeRoad.getStationFacilities().isEmpty()
                && afterRoad.getStationFacilities() != null) {
            return facilityCoverageByIdentityEquals(
                beforeRoad, loopLength, afterRoad, afterLength, seamShift);
        }
        return true;
    }

    private static boolean facilityCoverageByIdentityEquals(
            Road beforeRoad,
            double beforeLength,
            Road afterRoad,
            double afterLength,
            double seamShift) {
        java.util.List<FacilityIntervalPiece> beforePieces =
            mergeAdjacentFacilityPieces(facilityIntervalPieces(beforeRoad, beforeLength, 0.0));
        java.util.List<FacilityIntervalPiece> afterPieces =
            mergeAdjacentFacilityPieces(facilityIntervalPieces(afterRoad, afterLength, seamShift));
        if (beforePieces.size() != afterPieces.size()) {
            return false;
        }
        java.util.ArrayList<FacilityIntervalPiece> remaining = new java.util.ArrayList<>(afterPieces);
        for (FacilityIntervalPiece before : beforePieces) {
            int match = -1;
            for (int i = 0; i < remaining.size(); i++) {
                FacilityIntervalPiece after = remaining.get(i);
                if (!before.identity().equals(after.identity())) {
                    continue;
                }
                if (Math.abs(before.start() - after.start()) <= 1e-2
                        && Math.abs(before.end() - after.end()) <= 1e-2) {
                    match = i;
                    break;
                }
            }
            if (match < 0) {
                return false;
            }
            remaining.remove(match);
        }
        return remaining.isEmpty();
    }

    /**
     * Facility intervals in the pre-migrate station frame.
     * {@code seamShift} inverse-rotates after-migrate stations back for comparison.
     */
    private static java.util.List<FacilityIntervalPiece> facilityIntervalPieces(
            Road road,
            double loopLength,
            double seamShift) {
        java.util.List<FacilityIntervalPiece> pieces = new java.util.ArrayList<>();
        if (road.getStationFacilities() == null) {
            return pieces;
        }
        for (var run : road.getStationFacilities().getRuns()) {
            double end = run.getEndStation() != null ? run.getEndStation() : loopLength;
            if (!(end > run.getStartStation())) {
                continue;
            }
            String identity = run.getKind() + "|" + run.getSide() + "|"
                + java.util.Objects.toString(run.getMaterial(), "") + "|"
                + java.util.Objects.toString(run.getHeight(), "");
            if (Math.abs(seamShift) <= 1e-9) {
                pieces.add(new FacilityIntervalPiece(identity, run.getStartStation(), end));
                continue;
            }
            // Inverse of rotateByShift(s, shift): rotateByShift(s, -shift).
            for (double[] piece : com.plot.plugin.road.station.CyclicStationTransform.rotateInterval(
                    run.getStartStation(), end, -seamShift, loopLength)) {
                pieces.add(new FacilityIntervalPiece(identity, piece[0], piece[1]));
            }
        }
        pieces.sort(java.util.Comparator
            .comparing(FacilityIntervalPiece::identity)
            .thenComparingDouble(FacilityIntervalPiece::start)
            .thenComparingDouble(FacilityIntervalPiece::end));
        return pieces;
    }

    private static java.util.List<FacilityIntervalPiece> mergeAdjacentFacilityPieces(
            java.util.List<FacilityIntervalPiece> pieces) {
        if (pieces.isEmpty()) {
            return pieces;
        }
        java.util.List<FacilityIntervalPiece> merged = new java.util.ArrayList<>();
        FacilityIntervalPiece current = pieces.getFirst();
        for (int i = 1; i < pieces.size(); i++) {
            FacilityIntervalPiece next = pieces.get(i);
            if (current.identity().equals(next.identity())
                    && Math.abs(current.end() - next.start()) <= 1e-2) {
                current = new FacilityIntervalPiece(current.identity(), current.start(), next.end());
            } else {
                merged.add(current);
                current = next;
            }
        }
        merged.add(current);
        return merged;
    }

    private record FacilityIntervalPiece(String identity, double start, double end) {
    }

    /**
     * 批量修复道路拓扑：断开分量拆分、内部分叉拆分、闭合环提升、分段顺序同步。
     * 与认领末尾的 {@link RoadTopologyRoadSplitter#repairAfterAdopt} 相同。
     */
    public RoadTopologyRoadSplitter.RepairResult repairTopology(Road road) {
        if (rejectIfPendingEdit("拓扑修复")) {
            return new RoadTopologyRoadSplitter.RepairResult(0, 0, 0, false);
        }
        pushUndoSnapshot();
        try {
            RoadTopologyRoadSplitter.RepairResult result = road != null
                ? RoadTopologyRoadSplitter.repairRoad(network, road)
                : RoadTopologyRoadSplitter.repairAfterAdopt(network);
            if (result.migrationFailed()) {
                abortPendingNetworkEdit();
                status.warning(PlotI18n.tr("plugin.road.edit_crossing_migration_failed"));
                return result;
            }
            commitNetworkChange();
            return result;
        } catch (RuntimeException | Error ex) {
            if (hasPendingNetworkEdit()) abortPendingNetworkEdit();
            throw ex;
        }
    }

    /**
     * 单条道路一键自动修复（单次撤销步；无改动时不入撤销栈）。
     */
    public com.plot.plugin.road.repair.RoadAutoRepair.Result fixRoad(Road road) {
        if (road == null || rejectIfPendingEdit("自动修复道路")) {
            return new com.plot.plugin.road.repair.RoadAutoRepair.Result("", List.of(), List.of(), 0);
        }
        pushUndoSnapshot();
        try {
            com.plot.plugin.road.repair.RoadAutoRepair.Result result = com.plot.plugin.road.repair.RoadAutoRepair.fix(
                network,
                road,
                config,
                networkBuilder,
                () -> adoptIntersectionRepairPending = false);
            if (result.changed()) {
                commitNetworkChange();
            } else {
                // 无实际改动：丢弃暂存快照，避免空撤销步与无反馈的「假修复」。
                abortPendingNetworkEdit();
            }
            return result;
        } catch (RuntimeException | Error ex) {
            if (hasPendingNetworkEdit()) abortPendingNetworkEdit();
            throw ex;
        }
    }

    /**
     * 加载批量编辑的默认值（从当前选中的主要边）
     *
     * 重命名说明：原名 syncBatchEditDefaults 暗示"同步"操作，
     * 实际是加载和合并默认值，因此改为更清晰的名称。
     */
    public BatchEditDefaults loadBatchEditDefaults() {
        String primaryId = getPrimarySelectedEdgeId();
        String selectionKey = batchSelectionKey(primaryId);
        if (selectionKey.equals(lastBatchSelectionKey)) {
            return currentBatchEditDefaults();
        }
        lastBatchSelectionKey = selectionKey;
        batchEditDirtyFields.clear();
        RoadEdge primary = network.getEdge(getPrimarySelectedEdgeId());
        if (primary == null) {
            return currentBatchEditDefaults();
        }
        Road road = network.getRoadForEdge(primary);
        if (road == null) {
            return currentBatchEditDefaults();
        }
        batchEditWidth = road.getWidth() != null ? road.getWidth() : config.getRoadWidth();
        batchEditLaneCount = road.getCrossSection().getCarriageway().getEffectiveLaneCount();
        batchEditMaterial = road.getMaterial() != null
            ? road.getMaterial()
            : config.getSelectedMaterial();
        batchIncludeShoulder = road.getEffectiveIncludeShoulder(config);
        batchEditShoulderWidth = road.getShoulderWidth() != null
            ? road.getShoulderWidth()
            : config.getShoulderWidth();
        batchIncludeSidewalk = road.getEffectiveIncludeSidewalk(config);
        batchEditSidewalkWidth = road.getSidewalkWidth() != null
            ? road.getSidewalkWidth()
            : config.getSidewalkWidth();
        batchEditSidewalkMaterial = road.getSidewalkMaterial() != null
            ? road.getSidewalkMaterial()
            : config.getSelectedSidewalkMaterial();
        batchIncludeBikeLane = road.getEffectiveIncludeBikeLane(config);
        batchEditBikeLaneWidth = road.getBikeLaneWidth() != null
            ? road.getBikeLaneWidth()
            : 1;
        batchIncludeMedian = road.getIncludeMedian() != null && road.getIncludeMedian();
        batchEditMedianWidth = road.getMedianWidth() != null ? road.getMedianWidth() : 1;
        batchStreetlightSpacing = road.getStreetlightSpacing() != null
            ? road.getStreetlightSpacing()
            : 0;
        batchLaneDividers = road.getLaneDividers() != null
            ? road.getLaneDividers()
            : batchEditLaneCount > 1;
        batchCenterLineStyle = road.getCenterLineStyle() != null
            ? road.getCenterLineStyle()
            : CenterLineStyle.NONE;
        batchCenterLineSolid = road.getCenterLineSolid() != null
            ? road.getCenterLineSolid()
            : com.plot.plugin.road.model.section.MarkingRules.defaultSolidForStyle(batchCenterLineStyle);
        batchMarkingMaterial = road.getMarkingMaterial() != null
            ? road.getMarkingMaterial()
            : ResolvedCrossSection.DEFAULT_MARKING_MATERIAL;
        batchEditMaxSlope = road.getMaxSlope() != null ? road.getMaxSlope() : config.getMaxSlope();
        batchIncludeSlopeBatter = road.getEffectiveIncludeSlopeBatter(config);
        batchIncludeRetainingWall = road.getEffectiveIncludeRetainingWall(config);
        batchFillSlopeRatio = road.getFillSlopeRatio() != null
            ? road.getFillSlopeRatio()
            : road.getEffectiveFillSlopeRatio(config);
        batchCutSlopeRatio = road.getCutSlopeRatio() != null
            ? road.getCutSlopeRatio()
            : road.getEffectiveCutSlopeRatio(config);
        batchFillSlopeMaterial = road.getFillSlopeMaterial() != null
            ? road.getFillSlopeMaterial()
            : road.getEffectiveFillSlopeMaterial(config);
        batchCutSlopeMaterial = road.getCutSlopeMaterial() != null
            ? road.getCutSlopeMaterial()
            : road.getEffectiveCutSlopeMaterial(config);
        batchRetainingWallMaterial = road.getRetainingWallMaterial() != null
            ? road.getRetainingWallMaterial()
            : road.getEffectiveRetainingWallMaterial(config);
        batchGenerateBridgePillars = road.getEffectiveGenerateBridgePillars(config);
        batchBridgePierSpacingBlocks = road.getEffectiveBridgePierSpacingBlocks(config);
        batchBridgePierMaterial = road.getEffectiveBridgePierMaterial(config);
        batchBridgePierStyle = road.getEffectiveBridgePierStyle(config);
        batchBridgePierDiameterBlocks = road.getEffectiveBridgePierDiameterBlocks(config);
        batchBridgePierOffsetBlocks = road.getEffectiveBridgePierOffsetBlocks(config);
        batchIncludeBridgeGuardrail = road.getEffectiveIncludeBridgeGuardrail(config);
        batchBridgeGuardrailMaterial = road.getEffectiveBridgeGuardrailMaterial(config);
        batchBridgeGuardrailHeightBlocks = road.getEffectiveBridgeGuardrailHeightBlocks(config);
        return currentBatchEditDefaults();
    }

    private String batchSelectionKey(String primaryId) {
        return (primaryId != null ? primaryId : "") + "|" + String.join("|", selectedEdgeIds);
    }

    public BatchEditDefaults currentBatchEditDefaults() {
        return new BatchEditDefaults(
            batchEditWidth,
            batchEditLaneCount,
            batchEditMaterial,
            batchIncludeShoulder,
            batchEditShoulderWidth,
            batchIncludeSidewalk,
            batchEditSidewalkWidth,
            batchEditSidewalkMaterial,
            batchIncludeBikeLane,
            batchEditBikeLaneWidth,
            batchIncludeMedian,
            batchEditMedianWidth,
            batchStreetlightSpacing,
            batchLaneDividers,
            batchCenterLineStyle,
            batchCenterLineSolid,
            batchMarkingMaterial,
            batchIncludeSlopeBatter,
            batchIncludeRetainingWall,
            batchFillSlopeRatio,
            batchCutSlopeRatio,
            batchFillSlopeMaterial,
            batchCutSlopeMaterial,
            batchRetainingWallMaterial,
            batchEditMaxSlope,
            batchGenerateBridgePillars,
            batchBridgePierSpacingBlocks,
            batchBridgePierMaterial,
            batchBridgePierStyle,
            batchBridgePierDiameterBlocks,
            batchBridgePierOffsetBlocks,
            batchIncludeBridgeGuardrail,
            batchBridgeGuardrailMaterial,
            batchBridgeGuardrailHeightBlocks
        );
    }

    public void updateBatchEditDraft(BatchEditDefaults draft) {
        BatchEditDefaults before = currentBatchEditDefaults();
        markBatchDirtyFromDraftChange(before, draft);
        batchEditWidth = draft.width();
        batchEditLaneCount = draft.laneCount();
        batchEditMaterial = draft.material();
        batchIncludeShoulder = draft.includeShoulder();
        batchEditShoulderWidth = draft.shoulderWidth();
        batchIncludeSidewalk = draft.includeSidewalk();
        batchEditSidewalkWidth = draft.sidewalkWidth();
        batchEditSidewalkMaterial = draft.sidewalkMaterial();
        batchIncludeBikeLane = draft.includeBikeLane();
        batchEditBikeLaneWidth = draft.bikeLaneWidth();
        batchIncludeMedian = draft.includeMedian();
        batchEditMedianWidth = draft.medianWidth();
        batchStreetlightSpacing = draft.streetlightSpacing();
        batchLaneDividers = draft.laneDividers();
        batchCenterLineStyle = draft.centerLineStyle();
        batchCenterLineSolid = draft.centerLineSolid();
        batchMarkingMaterial = draft.markingMaterial();
        batchIncludeSlopeBatter = draft.includeSlopeBatter();
        batchIncludeRetainingWall = draft.includeRetainingWall();
        batchFillSlopeRatio = draft.fillSlopeRatio();
        batchCutSlopeRatio = draft.cutSlopeRatio();
        batchFillSlopeMaterial = draft.fillSlopeMaterial();
        batchCutSlopeMaterial = draft.cutSlopeMaterial();
        batchRetainingWallMaterial = draft.retainingWallMaterial();
        batchEditMaxSlope = draft.maxSlope();
        batchGenerateBridgePillars = draft.generateBridgePillars();
        batchBridgePierSpacingBlocks = draft.bridgePierSpacingBlocks();
        batchBridgePierMaterial = draft.bridgePierMaterial();
        batchBridgePierStyle = draft.bridgePierStyle();
        batchBridgePierDiameterBlocks = draft.bridgePierDiameterBlocks();
        batchBridgePierOffsetBlocks = draft.bridgePierOffsetBlocks();
        batchIncludeBridgeGuardrail = draft.includeBridgeGuardrail();
        batchBridgeGuardrailMaterial = draft.bridgeGuardrailMaterial();
        batchBridgeGuardrailHeightBlocks = draft.bridgeGuardrailHeightBlocks();
    }

    public int batchEditPendingFieldCount() {
        return batchEditDirtyFields.size();
    }

    public Set<RoadBatchEditField> batchEditDirtyFields() {
        return Set.copyOf(batchEditDirtyFields);
    }

    public void applyBatchEdit(BatchEditDefaults draft) {
        if (selectedEdgeIds.isEmpty()) {
            return;
        }
        prepareBatchEditFields(draft);
        if (batchEditDirtyFields.isEmpty()) {
            status.warning(PlotI18n.tr("plugin.road.batch_no_pending_changes"));
            return;
        }
        if (rejectIfPendingEdit("批量编辑")) {
            return;
        }
        mutateNetwork(() -> applyBatchEditToSelectedRoads(draft, true));
    }

    /** Applies only this window's changed fields to its captured road scope. */
    public void applyBatchEditWithinPendingEdit(BatchEditDefaults before, BatchEditDefaults after, Set<String> roadIds) {
        EnumSet<RoadBatchEditField> fields = changedBatchFields(before, after);
        for (String roadId : roadIds) {
            Road road = network.getRoad(roadId);
            if (road != null) applyDraftToRoad(road, after, fields);
        }
        lastBatchSelectionKey = "";
    }

    private void prepareBatchEditFields(BatchEditDefaults draft) {
        if (batchEditDirtyFields.isEmpty() && draft != null) {
            markBatchDirtyFromDraftChange(currentBatchEditDefaults(), draft);
        }
    }

    private void applyBatchEditToSelectedRoads(BatchEditDefaults draft, boolean notifySuccess) {
        EnumSet<RoadBatchEditField> fields = EnumSet.copyOf(batchEditDirtyFields);
        LinkedHashSet<String> updatedRoadIds = new LinkedHashSet<>();
        for (String edgeId : selectedEdgeIds) {
            RoadEdge edge = network.getEdge(edgeId);
            if (edge == null || edge.getRoadId() == null) {
                continue;
            }
            if (!updatedRoadIds.add(edge.getRoadId())) {
                continue;
            }
            Road road = network.getRoadForEdge(edge);
            if (road == null) {
                continue;
            }
            applyDraftToRoad(road, draft, fields);
        }
        batchEditDirtyFields.clear();
        if (notifySuccess) {
            status.success(PlotI18n.tr("plugin.road.batch_applied", updatedRoadIds.size()));
        }
    }

    private void markBatchDirtyFromDraftChange(BatchEditDefaults before, BatchEditDefaults after) {
        batchEditDirtyFields.addAll(changedBatchFields(before, after));
    }

    private static EnumSet<RoadBatchEditField> changedBatchFields(BatchEditDefaults before, BatchEditDefaults after) {
        EnumSet<RoadBatchEditField> fields = EnumSet.noneOf(RoadBatchEditField.class);
        if (before.width() != after.width()) {
            fields.add(RoadBatchEditField.WIDTH);
        }
        if (before.laneCount() != after.laneCount()) {
            fields.add(RoadBatchEditField.LANE_COUNT);
        }
        if (!Objects.equals(before.material(), after.material())) {
            fields.add(RoadBatchEditField.MATERIAL);
        }
        if (before.includeShoulder() != after.includeShoulder()) {
            fields.add(RoadBatchEditField.INCLUDE_SHOULDER);
        }
        if (before.shoulderWidth() != after.shoulderWidth()) {
            fields.add(RoadBatchEditField.SHOULDER_WIDTH);
        }
        if (before.includeSidewalk() != after.includeSidewalk()) {
            fields.add(RoadBatchEditField.INCLUDE_SIDEWALK);
        }
        if (before.sidewalkWidth() != after.sidewalkWidth()) {
            fields.add(RoadBatchEditField.SIDEWALK_WIDTH);
        }
        if (!Objects.equals(before.sidewalkMaterial(), after.sidewalkMaterial())) {
            fields.add(RoadBatchEditField.SIDEWALK_MATERIAL);
        }
        if (before.includeBikeLane() != after.includeBikeLane()) {
            fields.add(RoadBatchEditField.INCLUDE_BIKE_LANE);
        }
        if (before.bikeLaneWidth() != after.bikeLaneWidth()) {
            fields.add(RoadBatchEditField.BIKE_LANE_WIDTH);
        }
        if (before.includeMedian() != after.includeMedian()) {
            fields.add(RoadBatchEditField.INCLUDE_MEDIAN);
        }
        if (before.medianWidth() != after.medianWidth()) {
            fields.add(RoadBatchEditField.MEDIAN_WIDTH);
        }
        if (before.streetlightSpacing() != after.streetlightSpacing()) {
            fields.add(RoadBatchEditField.STREETLIGHT_SPACING);
        }
        if (before.laneDividers() != after.laneDividers()) {
            fields.add(RoadBatchEditField.LANE_DIVIDERS);
        }
        if (before.centerLineStyle() != after.centerLineStyle()
                || before.centerLineSolid() != after.centerLineSolid()) {
            fields.add(RoadBatchEditField.CENTER_LINE_STYLE);
        }
        if (!Objects.equals(before.markingMaterial(), after.markingMaterial())) {
            fields.add(RoadBatchEditField.MARKING_MATERIAL);
        }
        if (before.includeSlopeBatter() != after.includeSlopeBatter()) {
            fields.add(RoadBatchEditField.INCLUDE_SLOPE_BATTER);
        }
        if (before.includeRetainingWall() != after.includeRetainingWall()) {
            fields.add(RoadBatchEditField.INCLUDE_RETAINING_WALL);
        }
        if (before.fillSlopeRatio() != after.fillSlopeRatio()) {
            fields.add(RoadBatchEditField.FILL_SLOPE_RATIO);
        }
        if (before.cutSlopeRatio() != after.cutSlopeRatio()) {
            fields.add(RoadBatchEditField.CUT_SLOPE_RATIO);
        }
        if (!Objects.equals(before.fillSlopeMaterial(), after.fillSlopeMaterial())) {
            fields.add(RoadBatchEditField.FILL_SLOPE_MATERIAL);
        }
        if (!Objects.equals(before.cutSlopeMaterial(), after.cutSlopeMaterial())) {
            fields.add(RoadBatchEditField.CUT_SLOPE_MATERIAL);
        }
        if (!Objects.equals(before.retainingWallMaterial(), after.retainingWallMaterial())) {
            fields.add(RoadBatchEditField.RETAINING_WALL_MATERIAL);
        }
        if (before.maxSlope() != after.maxSlope()) {
            fields.add(RoadBatchEditField.MAX_SLOPE);
        }
        if (before.generateBridgePillars() != after.generateBridgePillars()) {
            fields.add(RoadBatchEditField.GENERATE_BRIDGE_PILLARS);
        }
        if (before.bridgePierSpacingBlocks() != after.bridgePierSpacingBlocks()) {
            fields.add(RoadBatchEditField.BRIDGE_PIER_SPACING);
        }
        if (!Objects.equals(before.bridgePierMaterial(), after.bridgePierMaterial())) {
            fields.add(RoadBatchEditField.BRIDGE_PIER_MATERIAL);
        }
        if (before.bridgePierStyle() != after.bridgePierStyle()) {
            fields.add(RoadBatchEditField.BRIDGE_PIER_STYLE);
        }
        if (before.bridgePierDiameterBlocks() != after.bridgePierDiameterBlocks()) {
            fields.add(RoadBatchEditField.BRIDGE_PIER_DIAMETER);
        }
        if (before.bridgePierOffsetBlocks() != after.bridgePierOffsetBlocks()) {
            fields.add(RoadBatchEditField.BRIDGE_PIER_OFFSET);
        }
        if (before.includeBridgeGuardrail() != after.includeBridgeGuardrail()) {
            fields.add(RoadBatchEditField.INCLUDE_BRIDGE_GUARDRAIL);
        }
        if (!Objects.equals(before.bridgeGuardrailMaterial(), after.bridgeGuardrailMaterial())) {
            fields.add(RoadBatchEditField.BRIDGE_GUARDRAIL_MATERIAL);
        }
        if (before.bridgeGuardrailHeightBlocks() != after.bridgeGuardrailHeightBlocks()) {
            fields.add(RoadBatchEditField.BRIDGE_GUARDRAIL_HEIGHT);
        }
        return fields;
    }

    public Road getRoadForEdge(RoadEdge edge) {
        return network.getRoadForEdge(edge);
    }

    private static void applyDraftToRoad(
            Road road,
            BatchEditDefaults draft,
            EnumSet<RoadBatchEditField> fields) {
        if (fields.contains(RoadBatchEditField.LANE_COUNT)) {
            road.setLaneCount(draft.laneCount());
        }
        if (fields.contains(RoadBatchEditField.LANE_DIVIDERS)) {
            road.setLaneDividers(draft.laneDividers());
        }
        if (fields.contains(RoadBatchEditField.CENTER_LINE_STYLE)) {
            road.setCenterLineStyle(draft.centerLineStyle());
            road.setCenterLineSolid(draft.centerLineSolid());
        }
        if (fields.contains(RoadBatchEditField.WIDTH)) {
            road.setWidth(draft.width());
        }
        if (fields.contains(RoadBatchEditField.MATERIAL)) {
            road.setMaterial(draft.material());
        }
        if (fields.contains(RoadBatchEditField.INCLUDE_SHOULDER)) {
            road.setIncludeShoulder(draft.includeShoulder());
        }
        if (fields.contains(RoadBatchEditField.SHOULDER_WIDTH) && draft.includeShoulder()) {
            road.setShoulderWidth(draft.shoulderWidth());
        }
        if (fields.contains(RoadBatchEditField.INCLUDE_SIDEWALK)) {
            road.setIncludeSidewalk(draft.includeSidewalk());
        }
        if (fields.contains(RoadBatchEditField.SIDEWALK_WIDTH) && draft.includeSidewalk()) {
            road.setSidewalkWidth(draft.sidewalkWidth());
        }
        if (fields.contains(RoadBatchEditField.SIDEWALK_MATERIAL) && draft.includeSidewalk()) {
            road.setSidewalkMaterial(draft.sidewalkMaterial());
        }
        if (fields.contains(RoadBatchEditField.INCLUDE_BIKE_LANE)) {
            road.setIncludeBikeLane(draft.includeBikeLane());
        }
        if (fields.contains(RoadBatchEditField.BIKE_LANE_WIDTH) && draft.includeBikeLane()) {
            road.setBikeLaneWidth(draft.bikeLaneWidth());
        }
        if (fields.contains(RoadBatchEditField.INCLUDE_MEDIAN)) {
            road.setIncludeMedian(draft.includeMedian());
        }
        if (fields.contains(RoadBatchEditField.MEDIAN_WIDTH) && draft.includeMedian()) {
            road.setMedianWidth(draft.medianWidth());
        }
        if (fields.contains(RoadBatchEditField.STREETLIGHT_SPACING)) {
            road.setStreetlightSpacing(draft.streetlightSpacing());
            var existingLamp = road.getCrossSection().getStreetFurniture().getRoadLampPlacement();
            if (existingLamp != null) {
                int spacing = draft.streetlightSpacing();
                if (spacing <= 0) {
                    road.getCrossSection().getStreetFurniture().setRoadLampPlacement(
                        new com.plot.plugin.road.lamp.RoadLampPlacement(
                            existingLamp.style(),
                            existingLamp.sides(),
                            existingLamp.spacing(),
                            existingLamp.inset(),
                            existingLamp.junctionSetback(),
                            false,
                            existingLamp.bridgeAllowed()));
                } else {
                    int clampedSpacing = Math.clamp(
                        spacing,
                        RoadParameterLimits.MIN_STREETLIGHT_SPACING,
                        RoadParameterLimits.MAX_STREETLIGHT_SPACING);
                    road.getCrossSection().getStreetFurniture().setRoadLampPlacement(
                        new com.plot.plugin.road.lamp.RoadLampPlacement(
                            existingLamp.style(),
                            existingLamp.sides(),
                            clampedSpacing,
                            existingLamp.inset(),
                            existingLamp.junctionSetback(),
                            true,
                            existingLamp.bridgeAllowed()));
                }
            }
        }
        if (fields.contains(RoadBatchEditField.LANE_DIVIDERS)) {
            road.setLaneDividers(draft.laneDividers());
        }
        if (fields.contains(RoadBatchEditField.CENTER_LINE_STYLE)) {
            road.setCenterLineStyle(draft.centerLineStyle());
            road.setCenterLineSolid(draft.centerLineSolid());
        }
        if (fields.contains(RoadBatchEditField.MARKING_MATERIAL)) {
            road.setMarkingMaterial(draft.markingMaterial());
        }
        if (fields.contains(RoadBatchEditField.INCLUDE_SLOPE_BATTER)
                || fields.contains(RoadBatchEditField.INCLUDE_RETAINING_WALL)) {
            if (draft.includeRetainingWall()) {
                road.setRoadsideEdgeMode(RoadsideEdgeMode.RETAINING_WALL);
            } else if (draft.includeSlopeBatter()) {
                road.setRoadsideEdgeMode(RoadsideEdgeMode.SLOPE_BATTER);
            } else {
                road.setRoadsideEdgeMode(RoadsideEdgeMode.NONE);
            }
        }
        if (draft.includeSlopeBatter()) {
            if (fields.contains(RoadBatchEditField.FILL_SLOPE_RATIO)) {
                road.setFillSlopeRatio(draft.fillSlopeRatio());
            }
            if (fields.contains(RoadBatchEditField.CUT_SLOPE_RATIO)) {
                road.setCutSlopeRatio(draft.cutSlopeRatio());
            }
            if (fields.contains(RoadBatchEditField.FILL_SLOPE_MATERIAL)) {
                road.setFillSlopeMaterial(draft.fillSlopeMaterial());
            }
            if (fields.contains(RoadBatchEditField.CUT_SLOPE_MATERIAL)) {
                road.setCutSlopeMaterial(draft.cutSlopeMaterial());
            }
        }
        if (draft.includeRetainingWall()
                && fields.contains(RoadBatchEditField.RETAINING_WALL_MATERIAL)) {
            road.setRetainingWallMaterial(draft.retainingWallMaterial());
        }
        if (fields.contains(RoadBatchEditField.GENERATE_BRIDGE_PILLARS)) {
            road.setGenerateBridgePillars(draft.generateBridgePillars());
        }
        if (fields.contains(RoadBatchEditField.BRIDGE_PIER_SPACING)) {
            road.setBridgePierSpacingBlocks(draft.bridgePierSpacingBlocks());
        }
        if (fields.contains(RoadBatchEditField.BRIDGE_PIER_MATERIAL)) {
            road.setBridgePierMaterial(draft.bridgePierMaterial());
        }
        if (fields.contains(RoadBatchEditField.BRIDGE_PIER_STYLE)) {
            road.setBridgePierStyle(draft.bridgePierStyle());
        }
        if (fields.contains(RoadBatchEditField.BRIDGE_PIER_DIAMETER)) {
            road.setBridgePierDiameterBlocks(draft.bridgePierDiameterBlocks());
        }
        if (fields.contains(RoadBatchEditField.BRIDGE_PIER_OFFSET)) {
            road.setBridgePierOffsetBlocks(draft.bridgePierOffsetBlocks());
        }
        if (fields.contains(RoadBatchEditField.INCLUDE_BRIDGE_GUARDRAIL)) {
            road.setIncludeBridgeGuardrail(draft.includeBridgeGuardrail());
        }
        if (fields.contains(RoadBatchEditField.BRIDGE_GUARDRAIL_MATERIAL)) {
            road.setBridgeGuardrailMaterial(draft.bridgeGuardrailMaterial());
        }
        if (fields.contains(RoadBatchEditField.BRIDGE_GUARDRAIL_HEIGHT)) {
            road.setBridgeGuardrailHeightBlocks(draft.bridgeGuardrailHeightBlocks());
        }
        // 批量面板只编辑横断面和附属设施。纵坡属于路线设计，不能因为用户只想改宽度
        // 就把第一条道路的坡度覆盖到所有选中道路。
    }

    /**
     * 单次提交局部坡度覆盖（含撤销快照、预览失效、EDITED 曲线校验）。
     */
    public boolean updateRoadSlopeOverrides(String edgeId, List<RoadEdge.SlopeOverride> draftOverrides) {
        if (edgeId == null || edgeId.isBlank() || draftOverrides == null) {
            return false;
        }
        RoadEdge edge = network.getEdge(edgeId);
        if (edge == null) {
            return false;
        }
        List<RoadEdge.SlopeOverride> normalized = normalizeSlopeOverrides(draftOverrides, edge.getLength());
        if (slopeOverridesEqual(normalized, edge.getSlopeOverrides())) {
            return false;
        }
        if (rejectIfPendingEdit("更新局部坡度覆盖")) {
            return false;
        }
        pushUndoSnapshot();
        try {
            pendingChangeKind = RoadChangeKind.GENERATION_SETTINGS;
            applyNormalizedSlopeOverrides(edge, normalized);
            commitNetworkChange(RoadChangeKind.GENERATION_SETTINGS);
            return true;
        } catch (RuntimeException | Error ex) {
            if (hasPendingNetworkEdit()) abortPendingNetworkEdit();
            throw ex;
        }
    }

    /**
     * 与 {@link #beginNetworkEdit(RoadChangeKind)} 配对：拖动结束时提交草稿，不重复推撤销帧。
     */
    public void commitRoadSlopeOverrides(String edgeId, List<RoadEdge.SlopeOverride> draftOverrides) {
        if (edgeId == null || edgeId.isBlank() || draftOverrides == null) {
            cancelPendingNetworkEdit();
            return;
        }
        RoadEdge edge = network.getEdge(edgeId);
        if (edge == null) {
            cancelPendingNetworkEdit();
            return;
        }
        List<RoadEdge.SlopeOverride> normalized = normalizeSlopeOverrides(draftOverrides, edge.getLength());
        if (slopeOverridesEqual(normalized, edge.getSlopeOverrides())) {
            cancelPendingNetworkEdit();
            return;
        }
        applyNormalizedSlopeOverrides(edge, normalized);
        finishNetworkEdit();
    }

    /**
     * 结束坡度覆盖拖动：草稿与 live 一致则取消撤销帧，否则提交草稿。
     * 与 {@link #beginNetworkEdit(RoadChangeKind)} 配对，用于切换分段或离开编辑区。
     */
    public void finishOrCancelRoadSlopeOverrides(String edgeId, List<RoadEdge.SlopeOverride> draftOverrides) {
        if (edgeId == null || edgeId.isBlank() || draftOverrides == null) {
            if (hasPendingNetworkEdit()) {
                cancelPendingNetworkEdit();
            }
            return;
        }
        RoadEdge edge = network.getEdge(edgeId);
        if (edge == null) {
            if (hasPendingNetworkEdit()) {
                cancelPendingNetworkEdit();
            }
            return;
        }
        List<RoadEdge.SlopeOverride> normalized = normalizeSlopeOverrides(draftOverrides, edge.getLength());
        if (slopeOverridesEqual(normalized, edge.getSlopeOverrides())) {
            if (hasPendingNetworkEdit()) {
                cancelPendingNetworkEdit();
            }
        } else {
            commitRoadSlopeOverrides(edgeId, draftOverrides);
        }
    }

    /** 是否存在尚未 {@link #commitNetworkChange()} 的撤销快照（如 ImGui 拖动中途）。 */
    public boolean hasPendingNetworkEdit() {
        return history.hasStagedPush();
    }

    /** 丢弃未提交的撤销帧（如拖动后数值未变化）。 */
    public void cancelPendingNetworkEdit() {
        uniformElevationDragActive = false;
        network = history.discardStagedPush(network);
        pendingChangeKind = RoadChangeKind.GENERAL;
        network.assertInvariants();
        ensureSelectionValid();
    }

    static List<RoadEdge.SlopeOverride> normalizeSlopeOverrides(
            List<RoadEdge.SlopeOverride> draftOverrides,
            double edgeLength) {
        List<RoadEdge.SlopeOverride> normalized = new ArrayList<>(draftOverrides.size());
        if (edgeLength <= 0.0) {
            return normalized;
        }
        for (RoadEdge.SlopeOverride override : draftOverrides) {
            if (override == null) {
                continue;
            }
            double start = Math.clamp(override.startDistance, 0.0, edgeLength);
            double end = Math.clamp(override.endDistance, 0.0, edgeLength);
            if (start > end) {
                end = start;
            }
            float maxSlope = RoadParameterLimits.clampGradePercent(override.maxSlope);
            normalized.add(new RoadEdge.SlopeOverride(start, end, maxSlope));
        }
        return normalized;
    }

    private void applyNormalizedSlopeOverrides(
            RoadEdge edge,
            List<RoadEdge.SlopeOverride> normalized) {
        edge.setSlopeOverrides(normalized);
        Road road = network.getRoadForEdge(edge);
        if (road != null) {
            invalidateEditedProfileIfGenerationConstraintsViolated(road);
        }
    }

    private void invalidateEditedProfileIfGenerationConstraintsViolated(Road road) {
        if (road.getEffectiveProfileSource() != com.plot.plugin.road.vertical.ProfileSource.EDITED) {
            return;
        }
        var failure = com.plot.plugin.road.vertical.EditedProfileRebindValidator.validate(
            network, road, config);
        if (failure != null) {
            road.setProfileSource(com.plot.plugin.road.vertical.ProfileSource.AUTO);
        }
    }

    public static boolean slopeOverridesEqual(
            List<RoadEdge.SlopeOverride> left,
            List<RoadEdge.SlopeOverride> right) {
        if (left.size() != right.size()) {
            return false;
        }
        for (int i = 0; i < left.size(); i++) {
            RoadEdge.SlopeOverride a = left.get(i);
            RoadEdge.SlopeOverride b = right.get(i);
            if (a.startDistance != b.startDistance
                || a.endDistance != b.endDistance
                || a.maxSlope != b.maxSlope) {
                return false;
            }
        }
        return true;
    }

    public static boolean hasOverlappingOverride(List<RoadEdge.SlopeOverride> overrides, int index) {
        if (overrides == null || index < 0 || index >= overrides.size()) {
            return false;
        }

        RoadEdge.SlopeOverride current = overrides.get(index);

        // 验证当前区间有效性：startDistance必须小于endDistance
        if (current.startDistance >= current.endDistance) {
            return true; // 无效区间视为重叠（阻止添加）
        }

        for (int i = 0; i < overrides.size(); i++) {
            if (i == index) {
                continue;
            }
            RoadEdge.SlopeOverride other = overrides.get(i);

            // 跳过无效的other区间
            if (other.startDistance >= other.endDistance) {
                continue;
            }

            // 标准区间重叠检测：A.start < B.end && A.end > B.start
            if (current.startDistance < other.endDistance && current.endDistance > other.startDistance) {
                return true;
            }
        }
        return false;
    }

    public static String junctionTypeLabel(RoadNetworkBuilder.JunctionType type) {
        return switch (type) {
            case ENDPOINT -> PlotI18n.tr("plugin.road.legend.endpoint");
            case THROUGH -> PlotI18n.tr("plugin.road.legend.through");
            case T_JUNCTION -> PlotI18n.tr("plugin.road.legend.t_junction");
            case CROSSROAD -> PlotI18n.tr("plugin.road.legend.crossroad");
            case COMPLEX -> PlotI18n.tr("plugin.road.legend.complex");
        };
    }

    public record BatchEditDefaults(
            int width,
            int laneCount,
            MaterialMix material,
            boolean includeShoulder,
            int shoulderWidth,
            boolean includeSidewalk,
            int sidewalkWidth,
            String sidewalkMaterial,
            boolean includeBikeLane,
            int bikeLaneWidth,
            boolean includeMedian,
            int medianWidth,
            int streetlightSpacing,
            boolean laneDividers,
            CenterLineStyle centerLineStyle,
            boolean centerLineSolid,
            String markingMaterial,
            boolean includeSlopeBatter,
            boolean includeRetainingWall,
            float fillSlopeRatio,
            float cutSlopeRatio,
            String fillSlopeMaterial,
            String cutSlopeMaterial,
            String retainingWallMaterial,
            float maxSlope,
            boolean generateBridgePillars,
            double bridgePierSpacingBlocks,
            String bridgePierMaterial,
            BridgePierStyle bridgePierStyle,
            int bridgePierDiameterBlocks,
            int bridgePierOffsetBlocks,
            boolean includeBridgeGuardrail,
            String bridgeGuardrailMaterial,
            int bridgeGuardrailHeightBlocks) {

        /** 兼容旧调用：桥梁字段取默认值；实线按样式默认。 */
        public BatchEditDefaults(
                int width,
                int laneCount,
                MaterialMix material,
                boolean includeShoulder,
                int shoulderWidth,
                boolean includeSidewalk,
                int sidewalkWidth,
                String sidewalkMaterial,
                boolean includeBikeLane,
                int bikeLaneWidth,
                boolean includeMedian,
                int medianWidth,
                int streetlightSpacing,
                boolean laneDividers,
                CenterLineStyle centerLineStyle,
                String markingMaterial,
                boolean includeSlopeBatter,
                boolean includeRetainingWall,
                float fillSlopeRatio,
                float cutSlopeRatio,
                String fillSlopeMaterial,
                String cutSlopeMaterial,
                String retainingWallMaterial,
                float maxSlope) {
            this(
                width,
                laneCount,
                material,
                includeShoulder,
                shoulderWidth,
                includeSidewalk,
                sidewalkWidth,
                sidewalkMaterial,
                includeBikeLane,
                bikeLaneWidth,
                includeMedian,
                medianWidth,
                streetlightSpacing,
                laneDividers,
                centerLineStyle,
                com.plot.plugin.road.model.section.MarkingRules.defaultSolidForStyle(centerLineStyle),
                markingMaterial,
                includeSlopeBatter,
                includeRetainingWall,
                fillSlopeRatio,
                cutSlopeRatio,
                fillSlopeMaterial,
                cutSlopeMaterial,
                retainingWallMaterial,
                maxSlope);
        }

        /** 横断面草稿转批量默认：桥梁字段取默认值。 */
        public BatchEditDefaults(
                int width,
                int laneCount,
                MaterialMix material,
                boolean includeShoulder,
                int shoulderWidth,
                boolean includeSidewalk,
                int sidewalkWidth,
                String sidewalkMaterial,
                boolean includeBikeLane,
                int bikeLaneWidth,
                boolean includeMedian,
                int medianWidth,
                int streetlightSpacing,
                boolean laneDividers,
                CenterLineStyle centerLineStyle,
                boolean centerLineSolid,
                String markingMaterial,
                boolean includeSlopeBatter,
                boolean includeRetainingWall,
                float fillSlopeRatio,
                float cutSlopeRatio,
                String fillSlopeMaterial,
                String cutSlopeMaterial,
                String retainingWallMaterial,
                float maxSlope) {
            this(
                width,
                laneCount,
                material,
                includeShoulder,
                shoulderWidth,
                includeSidewalk,
                sidewalkWidth,
                sidewalkMaterial,
                includeBikeLane,
                bikeLaneWidth,
                includeMedian,
                medianWidth,
                streetlightSpacing,
                laneDividers,
                centerLineStyle,
                centerLineSolid,
                markingMaterial,
                includeSlopeBatter,
                includeRetainingWall,
                fillSlopeRatio,
                cutSlopeRatio,
                fillSlopeMaterial,
                cutSlopeMaterial,
                retainingWallMaterial,
                maxSlope,
                true,
                RoadParameterLimits.DEFAULT_BRIDGE_PIER_SPACING_BLOCKS,
                ResolvedBridgeStructure.DEFAULT_PIER_MATERIAL,
                BridgePierStyle.SINGLE,
                RoadParameterLimits.DEFAULT_BRIDGE_PIER_DIAMETER_BLOCKS,
                RoadParameterLimits.DEFAULT_BRIDGE_PIER_OFFSET_BLOCKS,
                false,
                ResolvedBridgeStructure.DEFAULT_GUARDRAIL_MATERIAL,
                RoadParameterLimits.DEFAULT_BRIDGE_GUARDRAIL_HEIGHT_BLOCKS);
        }

        public BatchEditDefaults {
            bridgePierSpacingBlocks =
                RoadParameterLimits.clampBridgePierSpacingBlocks(bridgePierSpacingBlocks);
            bridgePierMaterial = bridgePierMaterial == null || bridgePierMaterial.isBlank()
                ? ResolvedBridgeStructure.DEFAULT_PIER_MATERIAL
                : bridgePierMaterial;
            bridgePierStyle = bridgePierStyle != null ? bridgePierStyle : BridgePierStyle.SINGLE;
            bridgePierDiameterBlocks = RoadParameterLimits.clampBridgePierDiameterStored(bridgePierDiameterBlocks);
            bridgePierOffsetBlocks = RoadParameterLimits.clampBridgePierOffsetStored(bridgePierOffsetBlocks);
            bridgeGuardrailMaterial = bridgeGuardrailMaterial == null || bridgeGuardrailMaterial.isBlank()
                ? ResolvedBridgeStructure.DEFAULT_GUARDRAIL_MATERIAL
                : bridgeGuardrailMaterial;
            bridgeGuardrailHeightBlocks =
                RoadParameterLimits.clampBridgeGuardrailHeightBlocks(bridgeGuardrailHeightBlocks);
        }

        /** 用横断面草稿字段替换，保留本对象的桥梁字段。 */
        public BatchEditDefaults mergeCrossSectionFrom(BatchEditDefaults crossSection) {
            if (crossSection == null) {
                return this;
            }
            return new BatchEditDefaults(
                crossSection.width(),
                crossSection.laneCount(),
                crossSection.material(),
                crossSection.includeShoulder(),
                crossSection.shoulderWidth(),
                crossSection.includeSidewalk(),
                crossSection.sidewalkWidth(),
                crossSection.sidewalkMaterial(),
                crossSection.includeBikeLane(),
                crossSection.bikeLaneWidth(),
                crossSection.includeMedian(),
                crossSection.medianWidth(),
                crossSection.streetlightSpacing(),
                crossSection.laneDividers(),
                crossSection.centerLineStyle(),
                crossSection.centerLineSolid(),
                crossSection.markingMaterial(),
                crossSection.includeSlopeBatter(),
                crossSection.includeRetainingWall(),
                crossSection.fillSlopeRatio(),
                crossSection.cutSlopeRatio(),
                crossSection.fillSlopeMaterial(),
                crossSection.cutSlopeMaterial(),
                crossSection.retainingWallMaterial(),
                crossSection.maxSlope(),
                generateBridgePillars,
                bridgePierSpacingBlocks,
                bridgePierMaterial,
                bridgePierStyle,
                bridgePierDiameterBlocks,
                bridgePierOffsetBlocks,
                includeBridgeGuardrail,
                bridgeGuardrailMaterial,
                bridgeGuardrailHeightBlocks);
        }

        public BatchEditDefaults withWidth(int newWidth) {
            return new BatchEditDefaults(
                newWidth,
                laneCount,
                material,
                includeShoulder,
                shoulderWidth,
                includeSidewalk,
                sidewalkWidth,
                sidewalkMaterial,
                includeBikeLane,
                bikeLaneWidth,
                includeMedian,
                medianWidth,
                streetlightSpacing,
                laneDividers,
                centerLineStyle,
                centerLineSolid,
                markingMaterial,
                includeSlopeBatter,
                includeRetainingWall,
                fillSlopeRatio,
                cutSlopeRatio,
                fillSlopeMaterial,
                cutSlopeMaterial,
                retainingWallMaterial,
                maxSlope,
                generateBridgePillars,
                bridgePierSpacingBlocks,
                bridgePierMaterial,
                bridgePierStyle,
                bridgePierDiameterBlocks,
                bridgePierOffsetBlocks,
                includeBridgeGuardrail,
                bridgeGuardrailMaterial,
                bridgeGuardrailHeightBlocks);
        }

        public BatchEditDefaults withLaneCount(int newLaneCount) {
            return new BatchEditDefaults(
                width,
                newLaneCount,
                material,
                includeShoulder,
                shoulderWidth,
                includeSidewalk,
                sidewalkWidth,
                sidewalkMaterial,
                includeBikeLane,
                bikeLaneWidth,
                includeMedian,
                medianWidth,
                streetlightSpacing,
                laneDividers,
                centerLineStyle,
                centerLineSolid,
                markingMaterial,
                includeSlopeBatter,
                includeRetainingWall,
                fillSlopeRatio,
                cutSlopeRatio,
                fillSlopeMaterial,
                cutSlopeMaterial,
                retainingWallMaterial,
                maxSlope,
                generateBridgePillars,
                bridgePierSpacingBlocks,
                bridgePierMaterial,
                bridgePierStyle,
                bridgePierDiameterBlocks,
                bridgePierOffsetBlocks,
                includeBridgeGuardrail,
                bridgeGuardrailMaterial,
                bridgeGuardrailHeightBlocks);
        }

        public BatchEditDefaults withBridgeStructure(
                boolean newGenerateBridgePillars,
                double newBridgePierSpacingBlocks,
                String newBridgePierMaterial,
                BridgePierStyle newBridgePierStyle,
                int newBridgePierDiameterBlocks,
                int newBridgePierOffsetBlocks,
                boolean newIncludeBridgeGuardrail,
                String newBridgeGuardrailMaterial,
                int newBridgeGuardrailHeightBlocks) {
            return new BatchEditDefaults(
                width,
                laneCount,
                material,
                includeShoulder,
                shoulderWidth,
                includeSidewalk,
                sidewalkWidth,
                sidewalkMaterial,
                includeBikeLane,
                bikeLaneWidth,
                includeMedian,
                medianWidth,
                streetlightSpacing,
                laneDividers,
                centerLineStyle,
                centerLineSolid,
                markingMaterial,
                includeSlopeBatter,
                includeRetainingWall,
                fillSlopeRatio,
                cutSlopeRatio,
                fillSlopeMaterial,
                cutSlopeMaterial,
                retainingWallMaterial,
                maxSlope,
                newGenerateBridgePillars,
                newBridgePierSpacingBlocks,
                newBridgePierMaterial,
                newBridgePierStyle,
                newBridgePierDiameterBlocks,
                newBridgePierOffsetBlocks,
                newIncludeBridgeGuardrail,
                newBridgeGuardrailMaterial,
                newBridgeGuardrailHeightBlocks);
        }

        /** 将批量草稿转为临时横断面，供预览与解析使用。 */
        public RoadCrossSection toCrossSection() {
            RoadCrossSection section = new RoadCrossSection();
            section.getCarriageway().setWidth(width);
            section.getCarriageway().setLaneCount(laneCount);
            section.getCarriageway().setMaterial(material);
            section.getShoulder().setEnabled(includeShoulder);
            section.getShoulder().setWidth(shoulderWidth);
            section.getSidewalk().setEnabled(includeSidewalk);
            section.getSidewalk().setWidth(sidewalkWidth);
            section.getSidewalk().setMaterial(sidewalkMaterial);
            section.getBikeLane().setEnabled(includeBikeLane);
            section.getBikeLane().setWidth(bikeLaneWidth);
            section.getMedian().setEnabled(includeMedian);
            section.getMedian().setWidth(medianWidth);
            section.getStreetFurniture().setStreetlightSpacing(streetlightSpacing);
            section.getMarkings().setLaneDividers(laneDividers);
            section.getMarkings().setCenterLineStyle(centerLineStyle);
            section.getMarkings().setCenterLineSolid(centerLineSolid);
            section.getMarkings().setMaterial(markingMaterial);
            if (includeRetainingWall) {
                section.getSlopeBatter().setMode(RoadsideEdgeMode.RETAINING_WALL);
            } else {
                section.getSlopeBatter().setEnabled(includeSlopeBatter);
            }
            section.getSlopeBatter().setFillRatio(fillSlopeRatio);
            section.getSlopeBatter().setCutRatio(cutSlopeRatio);
            section.getSlopeBatter().setFillMaterial(fillSlopeMaterial);
            section.getSlopeBatter().setCutMaterial(cutSlopeMaterial);
            section.getSlopeBatter().setWallMaterial(retainingWallMaterial);
            return section;
        }
    }
}
