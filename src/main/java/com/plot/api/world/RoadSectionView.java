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
                              int surfaceY, int carriagewayWidth, double from, double to, Bands bands, List<Integer> heights,
                              List<Vertex> via) {
    public RoadSectionView(String project, String file, String world, String dimension, String projection,
                           String road, String edge, long revision, double x0, double z0, double x1, double z1,
                           int surfaceY, int carriagewayWidth, double from, double to, Bands bands, List<Integer> heights) {
        this(project, file, world, dimension, projection, road, edge, revision, x0, z0, x1, z1,
            surfaceY, carriagewayWidth, from, to, bands, heights, List.of());
    }

    public record Vertex(double x, double z, double station) {
        public Vertex {
            if (!Double.isFinite(x) || !Double.isFinite(z) || !Double.isFinite(station) || station <= 0)
                throw new IllegalArgumentException("road_range");
        }
    }

    public record Accent(String material, float ratio) {
        public Accent {
            if (material == null || material.isBlank() || material.length() > 512 || !(ratio > 0 && ratio <= .5f))
                throw new IllegalArgumentException("road_source");
        }
    }

    /** Per-cell accent selection remains authoritative in the road plan. */
    public record Palette(String travel, String shoulder, String bike, String sidewalk, String median, Accent accent) {
        public Palette(String travel, String shoulder, String bike, String sidewalk, String median) {
            this(travel, shoulder, bike, sidewalk, median, null);
        }
        public Palette {
            for (String state : new String[]{travel, shoulder, bike, sidewalk, median})
                if (state == null || state.isBlank() || state.length() > 512)
                    throw new IllegalArgumentException("road_source");
        }
    }

    public record Bands(int shoulder, int bike, int sidewalk, int medianStart, int medianWidth, String theme,
                        Palette palette, Double rasterCenter) {
        public Bands(int shoulder, int bike, int sidewalk, int medianStart, int medianWidth, String theme,
                     Palette palette) {
            this(shoulder, bike, sidewalk, medianStart, medianWidth, theme, palette, null);
        }
        public Bands(int shoulder, int bike, int sidewalk, int medianStart, int medianWidth, String theme) {
            this(shoulder, bike, sidewalk, medianStart, medianWidth, theme, null);
        }
        public Bands {
            if (rasterCenter != null && !Double.isFinite(rasterCenter)) throw new IllegalArgumentException("road_source");
            if (shoulder < 0 || bike < 0 || sidewalk < 0 || medianStart < 0 || medianWidth < 0
                    || theme == null || theme.length() > 512) throw new IllegalArgumentException("road_source");
        }
    }

    public int totalWidth() { return carriagewayWidth + 2 * (bands.shoulder + bands.bike + bands.sidewalk); }
    public RoadSectionView {
        if (bands != null && bands.rasterCenter != null) {
            double center = x0 == x1 ? x0 : z0;
            if ((x0 != x1 && z0 != z1) || (via != null && !via.isEmpty())
                    || Math.abs(center - bands.rasterCenter) > 1)
                throw new IllegalArgumentException("road_source");
        }
        for (String s : List.of(project, file, world, dimension, projection, road, edge))
            if (s.isBlank() || s.length() > 4096) throw new IllegalArgumentException("road_source");
        if (bands == null || bands.medianStart + (long) bands.medianWidth > carriagewayWidth
                || bands.medianWidth >= carriagewayWidth
                || carriagewayWidth + 2L * (bands.shoulder + (long) bands.bike + bands.sidewalk) > 1024)
            throw new IllegalArgumentException("road_source");
        via = via == null ? List.of() : List.copyOf(via);
        if (via.size() > 62) throw new IllegalArgumentException("road_range");
        double px = x0, pz = z0, at = 0;
        for (var vertex : via) {
            if (vertex.station <= at || Math.abs(vertex.station - at - Math.hypot(vertex.x - px, vertex.z - pz)) > 1e-7)
                throw new IllegalArgumentException("road_range");
            px = vertex.x;
            pz = vertex.z;
            at = vertex.station;
        }
        double length = at + Math.hypot(x1 - px, z1 - pz);
        if (length <= at || !Double.isFinite(x0) || !Double.isFinite(z0))
            throw new IllegalArgumentException("road_range");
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

    public double length() {
        if (via.isEmpty()) return Math.hypot(x1 - x0, z1 - z0);
        var last = via.getLast();
        return last.station + Math.hypot(x1 - last.x, z1 - last.z);
    }

    private double coordinate(double station, boolean x) {
        double start = 0, value = x ? x0 : z0;
        for (var v : via) {
            double next = x ? v.x : v.z;
            if (station == v.station) return next;
            if (station < v.station)
                return value + (next - value) * ((station - start) / (v.station - start));
            value = next;
            start = v.station;
        }
        if (station == length()) return x ? x1 : z1;
        return value + ((x ? x1 : z1) - value) * ((station - start) / (length() - start));
    }

    public double x(double station) { return coordinate(station, true); }
    public double z(double station) { return coordinate(station, false); }
    public RoadSectionView slice(double start, double end) {
        if (start < from || end > to) throw new IllegalArgumentException("road_range");
        return new RoadSectionView(project, file, world, dimension, projection, road, edge, revision,
            x0, z0, x1, z1, surfaceY, carriagewayWidth, start, end, bands, heights, via);
    }

    public boolean sameSource(RoadSectionView other) {
        return other != null && project.equals(other.project) && file.equals(other.file)
            && world.equals(other.world) && dimension.equals(other.dimension) && projection.equals(other.projection)
            && road.equals(other.road) && edge.equals(other.edge);
    }

    public String digest() {
        try {
            String values = x0 + "|" + z0 + "|" + x1 + "|" + z1 + "|" + surfaceY + "|" + carriagewayWidth + "|" + bands + "|" + heights + "|" + via;
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(values.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    public record Column(int x, int z) {}
    public record Position(int x, int y, int z) {
        public Column column() { return new Column(x, z); }
    }
    public enum Clearance { ROAD_HEADROOM, SLOPE_EXCAVATION, TUNNEL_INTERIOR, GRADE_SEPARATION, UNKNOWN }
    public record Cell(String target, String role, String surfaceRoad, String expectedMaterial, String expectedLayer,
                       Clearance clearance, String matchedEdge) {
        public Cell(String target, String role, String surfaceRoad, String expectedMaterial, String expectedLayer,
                    Clearance clearance) {
            this(target, role, surfaceRoad, expectedMaterial, expectedLayer, clearance, null);
        }
        public Cell(String target, String role, String surfaceRoad, String expectedMaterial, String expectedLayer) {
            this(target, role, surfaceRoad, expectedMaterial, expectedLayer, Clearance.UNKNOWN);
        }
        public Cell(String target, String role, String surfaceRoad) {
            this(target, role, surfaceRoad, null, null);
        }
    }
    /** Keep the same view instance until recapture, even when the next geometry is identical. */
    public interface Reader extends Supplier<RoadSectionView> {
        Cell inspect(Position position);
        /** All design surface coordinates of the selected edge, including absent writes. */
        default java.util.Optional<java.util.Set<Position>> surfaces() { return java.util.Optional.empty(); }
        default java.util.Optional<java.util.Map<Position, Cell>> planCells() { return java.util.Optional.empty(); }
        default java.util.Map<Position, Cell> columns(java.util.Set<Column> columns) {
            throw new IllegalArgumentException("road_source");
        }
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
        var selected = current == null ? null : current.get();
        return source == current ? selected : null;
    }

    private static void verifyCapture(Reader reader, RoadSectionView live) {
        // Equal geometry can have different terrain, layers and placement records.
        if (source != reader || live != reader.get() || source != reader)
            throw new IllegalArgumentException("road_source");
    }

    public java.util.Optional<java.util.Map<Position, Cell>> planCells() {
        var reader = source;
        var live = reader == null ? null : reader.get();
        if (!sameSource(live) || revision != live.revision || !digest().equals(live.digest()))
            throw new IllegalArgumentException("road_source");
        var result = reader.planCells().map(cells -> {
            if (cells.size() > 32768) throw new IllegalArgumentException("road_compare_budget");
            return java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(cells));
        });
        verifyCapture(reader, live);
        return result;
    }

    public java.util.Optional<java.util.Set<Position>> selectedSurfaces() {
        var reader = source;
        var live = reader == null ? null : reader.get();
        if (!sameSource(live) || revision != live.revision || !digest().equals(live.digest()))
            throw new IllegalArgumentException("road_source");
        var result = reader.surfaces().map(positions -> {
            if (positions.size() > 32768) throw new IllegalArgumentException("road_compare_budget");
            return java.util.Set.copyOf(positions);
        });
        verifyCapture(reader, live);
        return result;
    }

    public java.util.Map<Position, Cell> inspectColumns(java.util.Set<Column> columns) {
        if (columns.size() > 24576) throw new IllegalArgumentException("road_compare_budget");
        var reader = source;
        var live = reader == null ? null : reader.get();
        if (!sameSource(live) || revision != live.revision || !digest().equals(live.digest()))
            throw new IllegalArgumentException("road_source");
        var cells = reader.columns(java.util.Set.copyOf(columns));
        if (cells.size() > 32768) throw new IllegalArgumentException("road_source");
        var result = java.util.Map.copyOf(cells);
        verifyCapture(reader, live);
        return result;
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
        verifyCapture(reader, live);
        return java.util.Map.copyOf(result);
    }
}
