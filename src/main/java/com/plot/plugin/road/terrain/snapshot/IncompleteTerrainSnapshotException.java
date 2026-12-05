package com.plot.plugin.road.terrain.snapshot;

/**
 * Phase 2.6.4.2B.1 (B.1-04): {@link SnapshotTerrainSampler} 的 fail-closed 专用异常。
 * <p>
 * 当查询命中未捕获列/未捕获 3D 体素、超出快照 Y 范围、缺少 Level-2 体素快照，
 * 或快照已失效时立刻抛出，绝不静默返回默认值或回退实时 {@code World} 读取。
 */
public final class IncompleteTerrainSnapshotException extends RuntimeException {

    public enum Reason {
        UNCAPTURED,
        OUT_OF_RANGE,
        INVALIDATED,
        VOLUME_SNAPSHOT_MISSING,
        UNLOADED_CHUNK
    }

    public enum QueryKind {
        SURFACE_Y,
        LOADED_SURFACE_Y,
        WATER_SURFACE,
        COLUMN_TOP_Y,
        CHUNK_LOADED,
        CROSS_SECTION_GROUND_Y,
        SOLID_BLOCK,
        FLUID_BLOCK,
        GRAVITY_BLOCK,
        CLEARABLE_DECORATION,
        CONSTRUCTION_OBSTRUCTION,
        WIRE_OBSTRUCTION
    }

    private final QueryKind queryKind;
    private final Reason reason;
    private final int worldX;
    private final int worldY;
    private final int worldZ;

    public IncompleteTerrainSnapshotException(
            QueryKind queryKind,
            Reason reason,
            int worldX,
            int worldY,
            int worldZ,
            String detail) {
        super(formatMessage(queryKind, reason, worldX, worldY, worldZ, detail));
        this.queryKind = queryKind != null ? queryKind : QueryKind.SURFACE_Y;
        this.reason = reason != null ? reason : Reason.UNCAPTURED;
        this.worldX = worldX;
        this.worldY = worldY;
        this.worldZ = worldZ;
    }

    public QueryKind queryKind() {
        return queryKind;
    }

    public Reason reason() {
        return reason;
    }

    public int worldX() {
        return worldX;
    }

    public int worldY() {
        return worldY;
    }

    public int worldZ() {
        return worldZ;
    }

    private static String formatMessage(
            QueryKind kind, Reason reason, int x, int y, int z, String detail) {
        String base = "Incomplete terrain snapshot [" + reason + "] for " + kind
            + " at (" + x + ", " + y + ", " + z + ")";
        return detail != null && !detail.isBlank() ? base + ": " + detail : base;
    }
}
