package com.plot.plugin.road.model.facility;

import java.util.Locale;
import java.util.Objects;

/**
 * 沿桩号区间的附属设施布置：从 {@code startStation}（含）起生效，至 {@code endStation}（含）或道路终点。
 */
public final class StationFacilityRun {

    public static final double MIN_RETAINING_WALL_HEIGHT = 1.0;
    public static final double MAX_RETAINING_WALL_HEIGHT = 16.0;

    private final double startStation;
    private final Double endStation;
    private final RoadFacilityKind kind;
    private final RoadFacilitySide side;
    private final String material;
    private final Double height;

    public StationFacilityRun(
            double startStation,
            Double endStation,
            RoadFacilityKind kind,
            RoadFacilitySide side,
            String material,
            Double height) {
        if (!Double.isFinite(startStation) || startStation < 0.0) {
            throw new IllegalArgumentException("startStation must be finite and non-negative");
        }
        double normalizedStart = startStation == 0.0 ? 0.0 : startStation;
        if (endStation != null && (!Double.isFinite(endStation) || endStation <= normalizedStart)) {
            throw new IllegalArgumentException("endStation must be finite and greater than startStation");
        }
        if (kind == null) {
            throw new IllegalArgumentException("kind is required");
        }
        if (side == null) {
            throw new IllegalArgumentException("side is required");
        }
        if (height != null && (!Double.isFinite(height) || height <= 0.0)) {
            throw new IllegalArgumentException("height must be finite and positive");
        }
        this.startStation = normalizedStart;
        this.endStation = endStation;
        this.kind = kind;
        this.side = side;
        this.material = sanitizeMaterial(material);
        this.height = height != null ? Math.min(MAX_RETAINING_WALL_HEIGHT, height) : null;
    }

    public static String sanitizeMaterial(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.equals("air") || lower.equals("minecraft:air")
                || lower.equals("cave_air") || lower.equals("minecraft:cave_air")
                || lower.equals("void_air") || lower.equals("minecraft:void_air")
                || lower.equals("water") || lower.equals("minecraft:water")
                || lower.equals("lava") || lower.equals("minecraft:lava")) {
            return null;
        }
        return trimmed;
    }

    public static StationFacilityRun of(
            double startStation,
            Double endStation,
            RoadFacilityKind kind,
            RoadFacilitySide side) {
        return new StationFacilityRun(startStation, endStation, kind, side, null, null);
    }

    public double getStartStation() {
        return startStation;
    }

    public Double getEndStation() {
        return endStation;
    }

    public RoadFacilityKind getKind() {
        return kind;
    }

    public RoadFacilitySide getSide() {
        return side;
    }

    public String getMaterial() {
        return material;
    }

    public Double getHeight() {
        return height;
    }

    public StationFacilityRun copy() {
        return new StationFacilityRun(startStation, endStation, kind, side, material, height);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof StationFacilityRun other)) {
            return false;
        }
        return Double.compare(startStation, other.startStation) == 0
            && Objects.equals(endStation, other.endStation)
            && kind == other.kind
            && side == other.side
            && Objects.equals(material, other.material)
            && Objects.equals(height, other.height);
    }

    @Override
    public int hashCode() {
        return Objects.hash(startStation, endStation, kind, side, material, height);
    }
}
