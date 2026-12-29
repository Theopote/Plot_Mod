package com.plot.plugin.bridge;

import java.util.List;
import java.util.Objects;

/** Bands run from the directed alignment's positive normal to its negative normal. */
public record BridgeCrossSection(Use use, List<Band> bands, String leftRailing, String rightRailing, Lights lights) {
    public enum LightsSide { LEFT, RIGHT, BOTH, ALTERNATE }
    public record Lights(LightsSide side, int spacing, String material) {
        public static final String DEFAULT_MATERIAL = "minecraft:sea_lantern";

        public Lights(LightsSide side, int spacing) {
            this(side, spacing, null);
        }

        public Lights {
            Objects.requireNonNull(side);
            if (spacing < 3 || spacing > 64) throw new IllegalArgumentException("light_spacing");
            material = material == null || material.isBlank() ? null : BridgeProject.canonicalState(material);
        }

        public String resolvedMaterial() {
            return material == null ? DEFAULT_MATERIAL : material;
        }

        Lights reversed() {
            return new Lights(switch (side) {
                case LEFT -> LightsSide.RIGHT;
                case RIGHT -> LightsSide.LEFT;
                default -> side;
            }, spacing, material);
        }
    }

    public BridgeCrossSection(Use use, List<Band> bands, String left, String right) {
        this(use, bands, left, right, null);
    }
    public BridgeCrossSection(Use use, List<Band> bands) {
        this(use, bands, null, null);
    }

    private static String railing(Band edge, String state) {
        if (state == null) return null;
        if (edge.kind() != Kind.EDGE) throw new IllegalArgumentException("railing_edge");
        return BridgeProject.canonicalState(state);
    }

    public boolean hasRailings() { return leftRailing != null || rightRailing != null; }

    public enum Use { GENERAL, ROAD, RAIL_BED, FOOT, RAIL_TRACK }
    public enum Kind { TRAVEL, WALK, MEDIAN, EDGE }

    public record Band(Kind kind, int width, String material) {
        public Band {
            Objects.requireNonNull(kind);
            if (width < 1 || width > BridgeProject.MAX_WIDTH) throw new IllegalArgumentException("width");
            material = BridgeProject.canonicalState(material);
        }

        boolean passable() { return kind == Kind.TRAVEL || kind == Kind.WALK; }
    }

    public BridgeCrossSection {
        Objects.requireNonNull(use);
        bands = List.copyOf(bands);
        if (bands.isEmpty() || bands.size() > 32 || bands.stream().noneMatch(Band::passable))
            throw new IllegalArgumentException("cross_passage");
        leftRailing = railing(bands.getFirst(), leftRailing);
        rightRailing = railing(bands.getLast(), rightRailing);
        if (lights != null && ((lights.side != LightsSide.RIGHT && leftRailing == null)
                || (lights.side != LightsSide.LEFT && rightRailing == null)))
            throw new IllegalArgumentException("railing_edge");
        if (bands.stream().mapToInt(Band::width).sum() > BridgeProject.MAX_WIDTH)
            throw new IllegalArgumentException("width");
    }

    public BridgeCrossSection reversed() {
        return new BridgeCrossSection(use, bands.reversed(), rightRailing, leftRailing, lights == null ? null : lights.reversed());
    }

    public int width() { return bands.stream().mapToInt(Band::width).sum(); }

    /** Partition a single deck footprint. Oblique supercover cells outside the ideal
     * rectangle belong to the outer band, including at the two ends. */
    static final class Partition {
        private final double x0, z0, ux, uz;
        private final int[] ends;
        private final BridgePath path;
        private final boolean reverse;

        Partition(BridgeProject.Design design) {
            var a = design.alignment();
            reverse = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
            // Equal-distance chord ties must use the same physical segment after reversal.
            path = a.shape() == null ? null : BridgePath.construction(reverse ? a.reversed() : a, design.section().width());
            if (path != null) {
                x0 = z0 = ux = uz = 0;
            } else {
                var deck = SlabPlanner.outline(design);

                var edge = deck[reverse ? 3 : 0];
                x0 = edge.x();
                z0 = edge.z();
                ux = (a.z2() - a.z1()) / a.length();
                uz = (a.x1() - a.x2()) / a.length();
            }
            var bands = design.section().crossSection().bands();
            ends = new int[bands.size()];
            int end = 0;
            for (int i = 0; i < ends.length; i++) {
                end += bands.get(i).width();
                ends[i] = end;
            }
        }

        double offset(int x, int z) {
            if (path != null) {
                double closest = Double.POSITIVE_INFINITY, lateral = 0;
                var frames = path.frames();
                for (int i = 1; i < frames.size(); i++) {
                    var a = frames.get(i - 1).point();
                    var b = frames.get(i).point();
                    double dx = b.x() - a.x(), dz = b.z() - a.z();
                    double vx = x + 0.5 - a.x(), vz = z + 0.5 - a.z();
                    double squared = dx * dx + dz * dz;
                    double t = Math.clamp((vx * dx + vz * dz) / squared, 0, 1);
                    double distance = Math.hypot(vx - t * dx, vz - t * dz);
                    if (distance < closest) {
                        closest = distance;
                        lateral = (dx * vz - dz * vx) / Math.sqrt(squared);
                    }
                }
                int width = ends[ends.length - 1];
                double u = width / 2.0 - lateral;
                // Own exact band boundaries in canonical order, including one-sided rails.
                if (reverse && u == Math.rint(u)) return Math.nextDown(width - u);
                return reverse ? width - u : u;
            }
            return (x + 0.5 - x0) * ux + (z + 0.5 - z0) * uz;
        }

        int index(int x, int z) {
            double offset = offset(x, z);
            for (int i = 0; i < ends.length - 1; i++) if (offset < ends[i]) return i;
            return ends.length - 1;
        }
    }
}
