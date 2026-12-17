package com.plot.plugin.bridge;

import java.util.List;
import java.util.Objects;

/** Bands run from the directed alignment's positive normal to its negative normal. */
public record BridgeCrossSection(Use use, List<Band> bands, String leftRailing, String rightRailing) {
    public BridgeCrossSection(Use use, List<Band> bands) {
        this(use, bands, null, null);
    }

    private static String railing(Band edge, String state) {
        if (state == null) return null;
        if (edge.kind() != Kind.EDGE) throw new IllegalArgumentException("railing_edge");
        return BridgeProject.canonicalState(state);
    }

    public boolean hasRailings() { return leftRailing != null || rightRailing != null; }

    public enum Use { GENERAL, ROAD, RAIL_BED, FOOT }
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
        if (bands.stream().mapToInt(Band::width).sum() > BridgeProject.MAX_WIDTH)
            throw new IllegalArgumentException("width");
    }

    public BridgeCrossSection reversed() {
        return new BridgeCrossSection(use, bands.reversed(), rightRailing, leftRailing);
    }

    public int width() { return bands.stream().mapToInt(Band::width).sum(); }

    /** Partition a single deck footprint. Oblique supercover cells outside the ideal
     * rectangle belong to the outer band, including at the two ends. */
    static final class Partition {
        private final double x0, z0, ux, uz;
        private final int[] ends;

        Partition(BridgeProject.Design design) {
            var a = design.alignment();
            var deck = SlabPlanner.outline(design);
            boolean reverse = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
            var edge = deck[reverse ? 3 : 0];
            x0 = edge.x();
            z0 = edge.z();
            ux = (a.z2() - a.z1()) / a.length();
            uz = (a.x1() - a.x2()) / a.length();
            var bands = design.section().crossSection().bands();
            ends = new int[bands.size()];
            int end = 0;
            for (int i = 0; i < ends.length; i++) {
                end += bands.get(i).width();
                ends[i] = end;
            }
        }

        double offset(int x, int z) {
            return (x + 0.5 - x0) * ux + (z + 0.5 - z0) * uz;
        }

        int index(int x, int z) {
            double offset = offset(x, z);
            for (int i = 0; i < ends.length - 1; i++) if (offset < ends[i]) return i;
            return ends.length - 1;
        }
    }
}
