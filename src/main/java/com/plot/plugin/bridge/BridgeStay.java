package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePlanner.Layout;
import com.plot.plugin.bridge.BridgeProject.Role;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import java.util.*;

/** Each stay joins a sampled tower vertex and a block immediately above its deck anchor. */
public record BridgeStay(Tower tower, Pattern pattern, int height, int count, BridgeSuspension suspension) {
    public BridgeStay(Tower tower, Pattern pattern, int height, int count) {
        this(tower, pattern, height, count, null);
    }

    public enum Tower { H, A, SINGLE, DIAMOND, INVERTED_Y }
    public enum Pattern { FAN, SEMI, HARP }

    public BridgeStay {
        if (suspension != null && (tower != Tower.H || count != 0 || pattern != Pattern.FAN))
            throw new IllegalArgumentException("suspension_size");
        if (tower == null || pattern == null || height < 10 || height > 48 || suspension == null && count < 2
                || count > 8 || count * 2 > height) throw new IllegalArgumentException("stay_size");
    }

    int anchorHeight(int index) {
        return switch (pattern) {
            case FAN -> height - count + index;
            case HARP -> (int) Math.round((double) height * index / count);
            case SEMI -> height - 2 * (count - index);
        };
    }

    private double offset(double edge, int y) {
        if (y <= 5) return edge;
        return switch (tower) {
            case A -> edge * (1 - .75 * (y - 5) / (height - 5));
            case DIAMOND -> {
                int waist = Math.max(6, (int) Math.round(height * 0.45));
                double flare = y <= waist
                    ? edge * (1.0 + 0.18 * (y - 5) / Math.max(1, waist - 5))
                    : edge * (1.18 - 1.03 * (y - waist) / Math.max(1, height - waist));
                // edge = width/2 - 1.5; keep |u| < width/2 so BridgeMembers.anchor never false-rejects wide decks.
                double limit = Math.abs(edge) + 1.5 - 1e-9;
                if (Math.abs(flare) > limit) flare = Math.copySign(limit, flare);
                yield flare;
            }
            case INVERTED_Y -> {
                int mergeY = Math.max(6, (int) Math.round(height * 0.62));
                if (y >= mergeY) yield 0.0;
                yield edge * (1.0 - (double) (y - 5) / Math.max(1, mergeY - 5));
            }
            default -> edge;
        };
    }

    Layout build(Layout layout) {
        var d = layout.design();
        var cross = d.section().crossSection();
        int spans = BridgeSpans.count(d);
        if (suspension != null && (spans != 3 || layout.abutments() == null
                || layout.abutments().bodyStart().isEmpty() || layout.abutments().bodyEnd().isEmpty()))
            throw new IllegalArgumentException("suspension_size");
        if (spans < 2 || spans > 3 || layout.supports() == null || cross == null)
            throw new IllegalArgumentException("stay_support");
        var m = new BridgeMembers(d, layout.sweeps(), layout.size());
        var partition = new BridgeCrossSection.Partition(d);
        var deck = BridgePlanner.deckCells(layout);
        var blocks = new TreeMap<BridgeRod, Role>();
        int walk = (int) d.elevation();
        boolean reverse = BridgeSpans.custom(d) && BridgeSpans.swapped(d);
        double[] stations = new double[spans + 1];
        for (int i = 0; i <= spans; i++) {
            double ratio = reverse ? (BridgeSpans.SCALE - d.spans().marks().get(spans - i).fraction())
                / (double) BridgeSpans.SCALE : BridgeSpans.ratio(d, i, spans);
            stations[i] = ratio * m.length;
        }
        int[] sides = tower == Tower.SINGLE ? new int[]{0} : new int[]{-1, 1};
        for (int i = 1; i < spans; i++) {
            double s = stations[i];
            var cap = layout.supports().stations().get((reverse ? spans - i : i) - 1).cap();
            double edge = m.width / 2 - 1.5;
            if (tower != Tower.SINGLE && edge < 2.5 || tower == Tower.SINGLE && m.width < 6)
                throw new IllegalArgumentException("stay_size");
            for (int side : sides) {
                var column = new ArrayList<BridgeRod>();
                for (int y = 0; y <= height; y++) {
                    var p = m.anchor(s, offset(side * edge, y), walk + y);
                    if (y == 0 && !cap.contains(new Cell(p.x(), p.z()))) throw new IllegalArgumentException("stay_support");
                    if (y > 0) BridgeRod.trace(column.getLast(), p, v -> blocks.put(v, Role.TOWER));
                    column.add(p);
                }
                // Symmetrical longitudinal thickening (2-block deep tower legs) for realistic proportions.
                for (double ds : new double[]{-0.5, 0.5}) {
                    BridgeRod prev = null;
                    for (int y = 0; y <= height; y++) {
                        var p = m.anchor(s + ds, offset(side * edge, y), walk + y);
                        boolean validLow = y >= 4 || (deck.contains(new Cell(p.x(), p.z()))
                            && cross.bands().get(partition.index(p.x(), p.z())).kind()
                                == (tower == Tower.SINGLE ? BridgeCrossSection.Kind.MEDIAN : BridgeCrossSection.Kind.EDGE));
                        if (validLow) {
                            if (prev != null) BridgeRod.trace(prev, p, v -> blocks.put(v, Role.TOWER));
                            else blocks.put(p, Role.TOWER);
                            prev = p;
                        } else {
                            prev = null;
                        }
                    }
                }
                if (suspension != null) continue;
                for (int dir : new int[]{-1, 1}) {
                    int next = i + dir;
                    double distance = Math.abs(stations[next] - s);
                    double reach = next == 0 || next == spans ? distance - 3 : distance / 2 - 1.5;
                    if (reach < count * 3) throw new IllegalArgumentException("stay_size");
                    for (int k = 1; k <= count; k++) {
                        var high = column.get(anchorHeight(k));
                        var low = m.anchor(s + dir * reach * k / count, side * edge, walk);
                        if (!deck.contains(new Cell(low.x(), low.z())) || blocks.containsKey(low))
                            throw new IllegalArgumentException("stay_size");
                        BridgeRod.trace(high, low, v -> blocks.putIfAbsent(v, Role.STAY));
                    }
                }
            }
            if (tower != Tower.SINGLE) {
                int[] beamHeights = switch (tower) {
                    case DIAMOND -> {
                        int waist = Math.max(6, (int) Math.round(height * 0.45));
                        yield waist < height - 2 ? new int[]{waist, height} : new int[]{height};
                    }
                    case INVERTED_Y -> {
                        int mergeY = Math.max(6, (int) Math.round(height * 0.62));
                        int midY = Math.max(5, (int) Math.round(mergeY * 0.72));
                        yield new int[]{midY};
                    }
                    default -> {
                        int topY = tower == Tower.A ? height : height - 2;
                        int midY = Math.max(6, (int) Math.round(height * (tower == Tower.A ? 0.55 : 0.58)));
                        yield midY < topY - 2 ? new int[]{midY, topY} : new int[]{topY};
                    }
                };
                for (int beamY : beamHeights) {
                    double beamOffset = offset(edge, beamY);
                    if (beamOffset <= 0.25) continue;
                    for (double ds : new double[]{-0.5, 0.0, 0.5}) {
                        BridgeRod.trace(
                            m.anchor(s + ds, -beamOffset, walk + beamY),
                            m.anchor(s + ds, beamOffset, walk + beamY),
                            v -> blocks.put(v, Role.TOWER));
                    }
                }
            }
        }
        if (suspension != null) for (int side : sides)
            suspension.connect(m, layout, blocks, stations, side * (m.width / 2 - 1.5), walk, height);
        for (var entry : blocks.entrySet()) {
            var p = entry.getKey();
            var cell = new Cell(p.x(), p.z());
            // Tower feet must sit on EDGE/MEDIAN. Stay cables may overfly TRAVEL as they rise from the deck.
            if (entry.getValue() == Role.TOWER && p.y() < walk + 4) {
                var band = cross.bands().get(partition.index(p.x(), p.z()));
                var required = tower == Tower.SINGLE ? BridgeCrossSection.Kind.MEDIAN : BridgeCrossSection.Kind.EDGE;
                if (band.kind() != required || !deck.contains(cell)) throw new BridgeSupports.Problem("clearance", cell);
            }
            m.column(cell, p.y(), p.y() + 1, entry.getValue());
        }
        return new Layout(d, m.sweeps(), m.size(), layout.supports(), layout.abutments());
    }
}
