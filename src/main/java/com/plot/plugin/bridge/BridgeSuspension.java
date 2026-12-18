package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.Role;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import java.util.*;

/** Main cable nodes are shared with vertical suspenders. Side cables terminate on abutment-backed blocks. */
public record BridgeSuspension(int sag, int spacing, int anchorHeight, int anchorWidth, int anchorDepth) {
    public BridgeSuspension(int sag, int spacing, int anchorHeight) {
        this(sag, spacing, anchorHeight, 1, 1);
    }

    public BridgeSuspension {
        if (anchorWidth < 1 || anchorWidth > 3 || anchorDepth < 1 || anchorDepth > 6
                || sag < 2 || sag > 32 || spacing < 3 || spacing > 24 || anchorHeight < 1 || anchorHeight > 6)
            throw new IllegalArgumentException("suspension_size");
    }

    double elevation(double t, int height) {
        if (!Double.isFinite(t) || t < 0 || t > 1 || height - sag < 4)
            throw new IllegalArgumentException("suspension_size");
        return height - 4 * sag * t * (1 - t);
    }

    void connect(BridgeMembers m, BridgePlanner.Layout layout, Map<BridgeRod, Role> blocks,
                 double[] stations, double u, int walk, int height) {
        double start = stations[1], end = stations[2], length = end - start;
        int divisions = (int) Math.round(length / spacing);
        if (divisions < 3 || length / divisions < 3 || length < 2 * sag || start < 6 || m.length - end < 6
                || anchorHeight >= height - sag) throw new IllegalArgumentException("suspension_size");
        var deck = BridgePlanner.deckCells(layout);
        var foot = layout.abutments();
        var first = m.anchor(start, u, walk + height);
        var last = m.anchor(end, u, walk + height);
        if (blocks.get(first) != Role.TOWER || blocks.get(last) != Role.TOWER)
            throw new IllegalArgumentException("contact");
        for (int side : new int[]{0, 1}) {
            if (anchorDepth > m.design.section().abutment().depth()) throw new IllegalArgumentException("contact");
            double s = side == 0 ? anchorDepth / 2.0 : m.length - anchorDepth / 2.0;
            var anchor = m.anchor(s, u, walk + anchorHeight - 1);
            boolean userStart = (side == 0) != BridgeSpans.swapped(m.design);
            var body = userStart ? foot.bodyStart() : foot.bodyEnd();
            var partition = new BridgeCrossSection.Partition(m.design);
            var cells = new LinkedHashSet<Cell>();
            for (var c : body) {
                double distance = side == 0 ? m.station(c) : m.length - m.station(c);
                double lateral = m.lateral(c) - u;
                if (distance < anchorDepth && lateral >= -anchorWidth / 2.0 && lateral < anchorWidth / 2.0)
                    cells.add(c);
            }
            cells.add(new Cell(anchor.x(), anchor.z()));
            for (var cell : cells) {
                if (!deck.contains(cell) || !body.contains(cell) || m.design.section().crossSection().bands()
                        .get(partition.index(cell.x(), cell.z())).kind() != BridgeCrossSection.Kind.EDGE)
                    throw new BridgeSupports.Problem("contact", cell);
                for (int y = walk; y <= anchor.y(); y++)
                    blocks.put(new BridgeRod(cell.x(), y, cell.z()), Role.ANCHORAGE);
            }
            BridgeRod.trace(anchor, side == 0 ? first : last, v -> blocks.putIfAbsent(v, Role.MAIN_CABLE));
        }
        var previous = first;
        // Insert exact hanger stations and midspan into a bounded chord-error subdivision.
        var samples = new TreeSet<Double>();
        int steps = 2 * (int) Math.ceil(Math.sqrt(sag / .15) / 2);
        for (int i = 1; i <= steps; i++) samples.add((double) i / steps);
        var hangers = new HashSet<Double>();
        for (int i = 1; i < divisions; i++) hangers.add((double) i / divisions);
        samples.addAll(hangers);
        var nodes = new ArrayList<BridgeRod>();
        for (double t : samples) {
            var node = t == 1 ? last : m.anchor(start + t * length, u, walk + (int) Math.round(elevation(t, height)));
            BridgeRod.trace(previous, node, v -> blocks.putIfAbsent(v, Role.MAIN_CABLE));
            if (hangers.contains(t)) nodes.add(node);
            previous = node;
        }
        for (var node : nodes) {
            var cell = new Cell(node.x(), node.z());
            if (!deck.contains(cell) || blocks.get(node) != Role.MAIN_CABLE)
                throw new BridgeSupports.Problem("contact", cell);
            for (int y = walk; y < node.y(); y++)
                blocks.putIfAbsent(new BridgeRod(node.x(), y, node.z()), Role.HANGER);
        }
    }
}
