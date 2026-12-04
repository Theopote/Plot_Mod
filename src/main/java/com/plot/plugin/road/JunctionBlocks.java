package com.plot.plugin.road;

import com.plot.plugin.road.pipeline.corridor.JunctionConstructionContext;
import com.plot.plugin.road.pipeline.corridor.JunctionConstructionReport;
import com.plot.plugin.road.pipeline.corridor.JunctionElevationField;
import com.plot.plugin.road.pipeline.corridor.JunctionValidationManifest;
import com.plot.plugin.road.pipeline.corridor.JunctionWorldFootprint;
import com.plot.plugin.road.solid.RoadSolidModel;

/**
 * 路口实体蓝图（平面坐标 + 标高 + 层），落地前不含 BlockPos。
 * <p>
 * 独立顶层类，避免 Loom/增量编译时嵌套 {@code $JunctionBlocks} 与外壳短暂不同步导致
 * {@link NoClassDefFoundError}。
 */
public final class JunctionBlocks {
    private final RoadSolidModel solids = new RoadSolidModel();
    /** PCB02: 立交上跨铁路续接实体独立存储，避免在栅格化时被绑定到下层路口参与边。 */
    private RoadSolidModel elevatedSolids = new RoadSolidModel();
    private java.util.Set<String> elevatedParticipantEdgeIds = java.util.Set.of();
    private JunctionConstructionReport report = JunctionConstructionReport.empty("");
    private JunctionValidationManifest validationManifest = JunctionValidationManifest.empty("");
    private JunctionElevationField elevationField = JunctionElevationField.inactive(0);
    private JunctionConstructionContext constructionContext =
        JunctionConstructionContext.openOnly("", JunctionWorldFootprint.empty(),
            JunctionElevationField.inactive(0), null);
    private String resolvedElevatedRoadId;

    public RoadSolidModel getSolids() {
        return solids;
    }

    public RoadSolidModel getElevatedSolids() {
        return elevatedSolids;
    }

    void setElevatedSolids(RoadSolidModel solids) {
        this.elevatedSolids = solids != null ? solids : new RoadSolidModel();
    }

    public java.util.Set<String> elevatedParticipantEdgeIds() {
        return elevatedParticipantEdgeIds;
    }

    void setElevatedParticipantEdgeIds(java.util.Set<String> edgeIds) {
        this.elevatedParticipantEdgeIds = edgeIds != null && !edgeIds.isEmpty()
            ? java.util.Set.copyOf(edgeIds)
            : java.util.Set.of();
    }

    public String resolvedElevatedRoadId() {
        return resolvedElevatedRoadId;
    }

    void setResolvedElevatedRoadId(String resolvedElevatedRoadId) {
        this.resolvedElevatedRoadId = resolvedElevatedRoadId;
    }

    public JunctionConstructionReport report() {
        return report;
    }

    public JunctionValidationManifest validationManifest() {
        return validationManifest;
    }

    public JunctionElevationField elevationField() {
        return elevationField;
    }

    public JunctionConstructionContext constructionContext() {
        return constructionContext;
    }

    void setReport(JunctionConstructionReport report) {
        this.report = report != null ? report : JunctionConstructionReport.empty("");
    }

    void setValidationManifest(JunctionValidationManifest validationManifest) {
        this.validationManifest = validationManifest != null
            ? validationManifest
            : JunctionValidationManifest.empty("");
    }

    void setElevationField(JunctionElevationField elevationField) {
        this.elevationField = elevationField != null
            ? elevationField
            : JunctionElevationField.inactive(0);
    }

    void setConstructionContext(JunctionConstructionContext constructionContext) {
        this.constructionContext = constructionContext != null
            ? constructionContext
            : JunctionConstructionContext.openOnly("", JunctionWorldFootprint.empty(),
                JunctionElevationField.inactive(0), null);
    }

    public boolean isEmpty() {
        return solids.isEmpty() && elevatedSolids.isEmpty();
    }

    /**
     * IGB04: 创建路口蓝图的完全隔离副本（深拷贝可变 {@link RoadSolidModel} 与参与边集合），
     * 防止跨预览会话共享或修改缓存中的路口实体。
     */
    public JunctionBlocks copyForIncrementalReuse() {
        JunctionBlocks copy = new JunctionBlocks();
        copy.solids.copyAllFromForIncrementalReuse(this.solids);
        copy.elevatedSolids = this.elevatedSolids.copyForIncrementalReuse();
        copy.elevatedParticipantEdgeIds = this.elevatedParticipantEdgeIds.isEmpty()
            ? java.util.Set.of()
            : java.util.Set.copyOf(this.elevatedParticipantEdgeIds);
        copy.report = this.report;
        copy.validationManifest = this.validationManifest;
        copy.elevationField = this.elevationField;
        copy.constructionContext = this.constructionContext;
        copy.resolvedElevatedRoadId = this.resolvedElevatedRoadId;
        return copy;
    }
}
