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
                              int surfaceY, int carriagewayWidth, double from, double to, Bands bands, List<Integer> heights) {
    public record Bands(int shoulder, int bike, int sidewalk, int medianStart, int medianWidth, String theme) {
        public Bands {
            if (shoulder < 0 || bike < 0 || sidewalk < 0 || medianStart < 0 || medianWidth < 0
                    || theme == null || theme.length() > 512) throw new IllegalArgumentException("road_source");
        }
    }

    public int totalWidth() { return carriagewayWidth + 2 * (bands.shoulder + bands.bike + bands.sidewalk); }
    public RoadSectionView {
        for (String s : List.of(project, file, world, dimension, projection, road, edge))
            if (s.isBlank() || s.length() > 4096) throw new IllegalArgumentException("road_source");
        if (bands == null || bands.medianStart + (long) bands.medianWidth > carriagewayWidth
                || bands.medianWidth >= carriagewayWidth
                || carriagewayWidth + 2L * (bands.shoulder + (long) bands.bike + bands.sidewalk) > 1024)
            throw new IllegalArgumentException("road_source");
        double length = Math.hypot(x1 - x0, z1 - z0);
        heights = List.copyOf(heights);
        if (!heights.isEmpty() && (heights.size() > 4097 || heights.size() != Math.ceil(length) + 1
                || heights.getFirst() != surfaceY)) throw new IllegalArgumentException("road_source");
        if (!Double.isFinite(length) || !Double.isFinite(from) || !Double.isFinite(to)
                || from < 0 || to > length || to - from < 1 || carriagewayWidth < 1)
            throw new IllegalArgumentException("road_range");
    }

    public int surfaceAt(double station) {
        if (heights.isEmpty()) return surfaceY;
        if (station >= length() - 1e-9) return heights.getLast();
        return heights.get(Math.clamp((int) Math.floor(station + 1e-9), 0, heights.size() - 1));
    }

    public double length() { return Math.hypot(x1 - x0, z1 - z0); }
    public double x(double station) { return x0 + (x1 - x0) * (station / length()); }
    public double z(double station) { return z0 + (z1 - z0) * (station / length()); }

    public RoadSectionView slice(double start, double end) {
        if (start < from || end > to) throw new IllegalArgumentException("road_range");
        return new RoadSectionView(project, file, world, dimension, projection, road, edge, revision,
            x0, z0, x1, z1, surfaceY, carriagewayWidth, start, end, bands, heights);
    }

    public boolean sameSource(RoadSectionView other) {
        return other != null && project.equals(other.project) && file.equals(other.file)
            && world.equals(other.world) && dimension.equals(other.dimension) && projection.equals(other.projection)
            && road.equals(other.road) && edge.equals(other.edge);
    }

    public String digest() {
        try {
            String values = x0 + "|" + z0 + "|" + x1 + "|" + z1 + "|" + surfaceY + "|" + carriagewayWidth + "|" + bands + "|" + heights;
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(values.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    public record Position(int x, int y, int z) {}
    public record Cell(String target, String role, String surfaceRoad) {}
    public interface Reader extends Supplier<RoadSectionView> {
        Cell inspect(Position position);
    }

    private static volatile Reader source;

    public static synchronized Runnable register(Reader reader) {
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

    /** Returns only the queried cells. Both snapshots must refer to the same live preview. */
    public java.util.Map<Position, Cell> inspect(java.util.Set<Position> positions) {
        var reader = source;
        if (positions.size() > 8192) throw new IllegalArgumentException("budget");
        var live = reader == null ? null : reader.get();
        if (!sameSource(live) || revision != live.revision || !digest().equals(live.digest()))
            throw new IllegalArgumentException("road_source");
        var result = new java.util.HashMap<Position, Cell>();
        for (var pos : positions) {
            var cell = reader.inspect(pos);
            if (cell != null) result.put(pos, cell);
        }
        if (source != reader || !live.equals(reader.get())) throw new IllegalArgumentException("road_source");
        return java.util.Map.copyOf(result);
    }
}
