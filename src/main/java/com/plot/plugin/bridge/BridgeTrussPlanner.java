package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePlanner.*;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import com.plot.plugin.bridge.BridgeTruss.*;
import java.util.*;

/** Resolve the semantic graph once. Chords own shared nodes, then posts/diagonals, then cross members. */
final class BridgeTrussPlanner {
    private final BridgeMembers members;
    private final BeamLevels levels;
    private final BridgeTruss truss;
    private final double[] stations;
    private final Map<BridgeRod, Role> voxels = new TreeMap<>();
    private final Set<Cell> deck;
    private final Map<Node, BridgeRod> anchors = new HashMap<>();

    private BridgeTrussPlanner(BridgeMembers members, int n) {
        this.members = members;
        var d = members.design;
        levels = BeamLevels.of(d);
        truss = d.section().truss();
        var abut = d.section().abutment();
        if (abut == null || abut.placement() != AbutmentPlacement.BOTH || abut.width() != members.width
                || n > 1 && d.section().support().capWidth() != members.width)
            throw new IllegalArgumentException("truss_support");
        if (members.width < 2 * truss.chordWidth() + 7 || d.section().crossSection() != null)
            throw new IllegalArgumentException("truss_size");
        deck = members.strip(0, members.width);
        stations = new double[n + 1];
        stations[0] = abut.depth() / 2.0;
        stations[n] = members.length - stations[0];
        boolean reversed = BridgeSpans.custom(d) && BridgeSpans.swapped(d);
        for (int i = 1; i < n; i++) {
            double t = reversed ? (BridgeSpans.SCALE - d.spans().marks().get(n - i).fraction())
                / (double) BridgeSpans.SCALE : BridgeSpans.ratio(d, i, n);
            stations[i] = members.length * t;
        }
        for (int i = 1; i <= n; i++) {
            double panel = (stations[i] - stations[i - 1]) / truss.panels();
            if (panel < Math.max(4, 2 * truss.webWidth() + 1) || panel > 3 * truss.height())
                throw new IllegalArgumentException("truss_size");
        }
    }

    private BridgeRod anchor(Node node, int inset) {
        if (inset == 0 && anchors.containsKey(node)) return anchors.get(node);
        int count = truss.panels();
        int span = Math.min(stations.length - 2, node.index() / count);
        double ratio = (double) (node.index() - span * count) / count;
        double s = stations[span] + ratio * (stations[span + 1] - stations[span]);
        int upper = truss.placement() == Placement.THROUGH
            ? levels.walkY() + truss.height() : levels.deckUnderside() - 1;
        var p = members.anchor(s, node.side() * (members.width / 2 - .5 - inset),
            node.high() ? upper : levels.bearingY());
        if (inset == 0) anchors.put(node, p);
        return p;
    }

    private void emit(BridgeRod p, Role role) {
        var c = new Cell(p.x(), p.z());
        if (p.y() >= levels.deckUnderside() && p.y() < levels.walkY()) {
            if (!deck.contains(c)) throw new IllegalArgumentException("contact");
            return; // existing deck blocks are the interface, never duplicate a deck write
        }
        if (p.y() >= levels.walkY() && p.y() < levels.walkY() + BridgeApproachAnalysis.CLEARANCE
                && Math.abs(members.lateral(c)) < 2.5) throw new IllegalArgumentException("clearance");
        voxels.putIfAbsent(p, role);
        if (voxels.size() + members.size() > SlabPlanner.MAX_WRITES) throw new IllegalArgumentException("budget");
    }

    private void build(Graph graph) {
        for (var node : graph.nodes()) anchor(node, 0);
        if (new HashSet<>(anchors.values()).size() != graph.nodes().size())
            throw new IllegalArgumentException("truss_size");
        for (var part : Part.values()) for (var edge : graph.edges()) if (edge.part() == part) {
            Role role = switch (part) {
                case CHORD -> Role.TRUSS_CHORD;
                case DIAGONAL, POST -> Role.TRUSS_WEB;
                case CROSS -> Role.TRUSS_CROSS;
            };
            for (int i = 0; i < edge.width(); i++) {
                var a = anchor(edge.a(), i);
                var b = anchor(edge.b(), i);
                BridgeRod.trace(a, b, p -> emit(p, role));
                if (i > 0) {
                    BridgeRod.trace(anchor(edge.a(), i - 1), a, p -> emit(p, role));
                    BridgeRod.trace(anchor(edge.b(), i - 1), b, p -> emit(p, role));
                }
            }
        }
        for (var entry : voxels.entrySet()) {
            var p = entry.getKey();
            members.column(new Cell(p.x(), p.z()), p.y(), p.y() + 1, entry.getValue());
        }
    }

    static Layout prepare(Design d, List<Sweep> deck, int total) {
        int n = BridgeSpans.count(d);
        var graph = d.section().truss().graph(n);
        var members = new BridgeMembers(d, deck, total);
        var planner = new BridgeTrussPlanner(members, n);
        planner.build(graph);
        var bearing = new HashSet<Cell>();
        for (var p : planner.voxels.keySet()) if (p.y() == planner.levels.bearingY())
            bearing.add(new Cell(p.x(), p.z()));
        var supports = n > 1 ? BridgeSupports.prepare(d, members.size(), List.of(bearing)) : null;
        Set<Cell> exclusive = new HashSet<>();
        if (supports != null) for (var station : supports.stations()) exclusive.addAll(station.cap());
        var abutments = BridgeAbutments.prepare(d, exclusive, List.of(bearing));
        for (int i = 0; i <= n; i++) {
            int index = BridgeSpans.custom(d) && BridgeSpans.swapped(d) ? n - i : i;
            var cells = i == 0 ? (BridgeSpans.swapped(d) ? abutments.bodyEnd() : abutments.bodyStart())
                : i == n ? (BridgeSpans.swapped(d) ? abutments.bodyStart() : abutments.bodyEnd())
                : supports.stations().get(index - 1).cap();
            for (int side : new int[]{-1, 1}) {
                var p = planner.anchor(new Node(i * planner.truss.panels(), side, false), 0);
                if (!cells.contains(new Cell(p.x(), p.z()))) throw new IllegalArgumentException("contact");
            }
        }
        return new Layout(d, members.sweeps(), members.size(), supports, abutments);
    }

    static void checkPassage(Design d, List<Sweep> sweeps, SlabPlanner.Site site, ProbeBudget budget) {
        var t = d.section().truss();
        if (t == null || t.placement() != Placement.THROUGH) return;
        if (!(site instanceof BridgeSupports.Land land)) throw new IllegalArgumentException("no_ground");
        var members = new BridgeMembers(d, List.of(), 0);
        for (var sweep : sweeps) if (sweep.role() == Role.DECK_SURFACE)
            for (var row : sweep.rows()) for (int x = row.start(); x < row.end(); x++) {
                var c = new Cell(x, row.z());
                if (Math.abs(members.lateral(c)) >= 2.5) continue;
                for (int y = sweep.top(); y < sweep.top() + BridgeApproachAnalysis.CLEARANCE; y++) {
                    budget.read(c);
                    if (land.probe(c, y).kind() != BridgeSupports.Kind.AIR)
                        throw new BridgeSupports.Problem("clearance", c);
                }
            }
    }
}
