package com.plot.plugin.bridge;

import java.util.*;

/** Panel nodes are indexed in canonical station order. Adjacent spans share their end posts. */
public record BridgeTruss(Pattern pattern, Placement placement, int height, int panels,
                          int chordWidth, int webWidth, boolean overhead) {
    public enum Pattern { WARREN, PRATT, HOWE }
    public enum Placement { THROUGH, DECK }
    enum Part { CHORD, DIAGONAL, POST, CROSS }
    record Node(int index, int side, boolean high) {}
    record Edge(Node a, Node b, Part part, int width) {}
    record Graph(List<Node> nodes, List<Edge> edges) {}

    public BridgeTruss {
        Objects.requireNonNull(pattern);
        Objects.requireNonNull(placement);
        if (height < 4 || height > 24 || panels < 2 || panels > 64 || panels % 2 != 0
                || webWidth < 1 || webWidth > 2 || chordWidth < webWidth || chordWidth > 3)
            throw new IllegalArgumentException("truss_size");
    }

    int belowDeck() { return placement == Placement.DECK ? height + 1 : 1; }

    Graph graph(int spans) {
        if (spans < 1 || (long) spans * panels > 256) throw new IllegalArgumentException("budget");
        var nodes = new ArrayList<Node>();
        var edges = new ArrayList<Edge>();
        int last = panels * spans;
        for (int i = 0; i <= last; i++) {
            for (int side : new int[]{-1, 1}) {
                var low = new Node(i, side, false);
                var high = new Node(i, side, true);
                nodes.add(low);
                nodes.add(high);
                if (pattern != Pattern.WARREN || i % panels == 0)
                    edges.add(new Edge(low, high, Part.POST, webWidth));
                if (i == last) continue;
                var nextLow = new Node(i + 1, side, false);
                var nextHigh = new Node(i + 1, side, true);
                edges.add(new Edge(low, nextLow, Part.CHORD, chordWidth));
                edges.add(new Edge(high, nextHigh, Part.CHORD, chordWidth));
                boolean rises = switch (pattern) {
                    case WARREN -> i % 2 == 0;
                    case PRATT -> i % panels >= panels / 2;
                    case HOWE -> i % panels < panels / 2;
                };
                edges.add(new Edge(rises ? low : high, rises ? nextHigh : nextLow, Part.DIAGONAL, webWidth));
            }
            edges.add(new Edge(new Node(i, -1, false), new Node(i, 1, false), Part.CROSS, 1));
            if (overhead || i % panels == 0)
                edges.add(new Edge(new Node(i, -1, true), new Node(i, 1, true), Part.CROSS, 1));
        }
        return new Graph(List.copyOf(nodes), List.copyOf(edges));
    }
}
