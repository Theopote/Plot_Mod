package com.plot.api.world;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Supplier;

/** Optional, client-thread read port. No network objects or placement permissions cross this boundary. */
public record RoadSectionView(String project, String file, String world, String dimension, String projection,
                              String road, String edge, long revision, double x0, double z0, double x1, double z1,
                              int surfaceY, int carriagewayWidth, double from, double to) {
    public RoadSectionView {
        for (String s : List.of(project, file, world, dimension, projection, road, edge))
            if (s.isBlank() || s.length() > 4096) throw new IllegalArgumentException("road_source");
        double length = Math.hypot(x1 - x0, z1 - z0);
        if (!Double.isFinite(length) || !Double.isFinite(from) || !Double.isFinite(to)
                || from < 0 || to > length || to - from < 1 || carriagewayWidth < 1)
            throw new IllegalArgumentException("road_range");
    }

    public double length() { return Math.hypot(x1 - x0, z1 - z0); }
    public double x(double station) { return x0 + (x1 - x0) * (station / length()); }
    public double z(double station) { return z0 + (z1 - z0) * (station / length()); }

    public RoadSectionView slice(double start, double end) {
        if (start < from || end > to) throw new IllegalArgumentException("road_range");
        return new RoadSectionView(project, file, world, dimension, projection, road, edge, revision,
            x0, z0, x1, z1, surfaceY, carriagewayWidth, start, end);
    }

    public boolean sameSource(RoadSectionView other) {
        return other != null && project.equals(other.project) && file.equals(other.file)
            && world.equals(other.world) && dimension.equals(other.dimension) && projection.equals(other.projection)
            && road.equals(other.road) && edge.equals(other.edge);
    }

    public String digest() {
        try {
            String values = x0 + "|" + z0 + "|" + x1 + "|" + z1 + "|" + surfaceY + "|" + carriagewayWidth;
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(values.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static volatile Supplier<RoadSectionView> source;

    public static synchronized Runnable register(Supplier<RoadSectionView> reader) {
        source = java.util.Objects.requireNonNull(reader);
        return () -> {
            synchronized (RoadSectionView.class) {
                if (source == reader) source = null;
            }
        };
    }

    public static RoadSectionView selected() {
        var current = source;
        return current == null ? null : current.get();
    }
}
