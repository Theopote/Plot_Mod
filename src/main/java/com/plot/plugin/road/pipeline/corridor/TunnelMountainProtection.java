package com.plot.plugin.road.pipeline.corridor;

import com.plot.plugin.road.RoadConstructionType;
import com.plot.plugin.road.RoadDimensionUtils;
import com.plot.plugin.road.model.section.ResolvedCrossSection;

import java.util.HashSet;
import java.util.Set;

/**
 * 隧道洞身/洞门/棚洞的山体保护柱：开放式边坡与边坡清障不得切入这些柱。
 * <p>
 * 仅看站点 constructionType 不够——OPEN 路基的边坡射线会伸进邻近洞顶山体；
 * 这里用隧道族净空柱形成统一的空间拒绝域。洞门外侧仍允许开放放坡清地形盖。
 */
public final class TunnelMountainProtection {
    private final Set<ColumnKey> protectedColumns;

    private TunnelMountainProtection(Set<ColumnKey> protectedColumns) {
        this.protectedColumns = Set.copyOf(protectedColumns);
    }

    public static TunnelMountainProtection none() {
        return new TunnelMountainProtection(Set.of());
    }

    /**
     * Per-clearance-cell protection using each cell's local {@code envelopeWidthBlocks}.
     * Missing envelope → seed-only protect (no global/first-station radius).
     */
    public static TunnelMountainProtection from(RoadCorridorPlan plan) {
        if (plan == null) {
            return none();
        }
        Set<ColumnKey> protectedColumns = new HashSet<>();
        for (var entry : plan.clearanceEntries()) {
            RoadConstructionType type = entry.getValue().constructionType();
            if (type == null) {
                continue;
            }
            if (type != RoadConstructionType.TUNNEL
                    && type != RoadConstructionType.TUNNEL_PORTAL
                    && !type.isRockShelter()) {
                continue;
            }
            ColumnKey seed = entry.getKey();
            int bodyRadius = localBodyRadius(entry.getValue());
            for (int dx = -bodyRadius; dx <= bodyRadius; dx++) {
                for (int dz = -bodyRadius; dz <= bodyRadius; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) > bodyRadius) {
                        continue;
                    }
                    protectedColumns.add(new ColumnKey(seed.worldX() + dx, seed.worldZ() + dz));
                }
            }
        }
        return protectedColumns.isEmpty() ? none() : new TunnelMountainProtection(protectedColumns);
    }

    /**
     * @deprecated Use {@link #from(RoadCorridorPlan)} — global section radius is no longer authoritative.
     */
    @Deprecated
    public static TunnelMountainProtection from(RoadCorridorPlan plan, ResolvedCrossSection crossSection) {
        return from(plan);
    }

    private static int localBodyRadius(ClearanceCell cell) {
        Integer envelope = cell.envelopeWidthBlocks();
        if (envelope == null || envelope <= 0) {
            return 0;
        }
        int halfWidth = Math.max(1, Math.abs(RoadDimensionUtils.maxLateralOffset(envelope)));
        return halfWidth + 1;
    }

    public boolean isEmpty() {
        return protectedColumns.isEmpty();
    }

    public boolean protects(ColumnKey key) {
        return key != null && protectedColumns.contains(key);
    }

    public boolean protects(int worldX, int worldZ) {
        return protectedColumns.contains(new ColumnKey(worldX, worldZ));
    }

    public int protectedColumnCount() {
        return protectedColumns.size();
    }

    /**
     * 删除落在保护柱上的开放边坡单元，避免随后清障/切方掏穿山体。
     */
    public void scrubOpenBatter(RoadCorridorPlan plan) {
        if (plan == null || protectedColumns.isEmpty()) {
            return;
        }
        for (ColumnKey key : protectedColumns) {
            plan.removeSlopeCell(key);
        }
    }
}
