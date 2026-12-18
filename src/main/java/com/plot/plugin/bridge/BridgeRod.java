package com.plot.plugin.bridge;

import java.util.*;
import java.util.function.Consumer;

/** Minimal Manhattan path through a line between two block centers. Each event advances
 * one face; canonical ordering resolves simultaneous boundary crossings deterministically. */
record BridgeRod(int x, int y, int z) implements Comparable<BridgeRod> {
    public int compareTo(BridgeRod other) {
        int c = Integer.compare(x, other.x);
        if (c == 0) c = Integer.compare(z, other.z);
        return c == 0 ? Integer.compare(y, other.y) : c;
    }

    static void trace(BridgeRod a, BridgeRod b, Consumer<BridgeRod> emit) {
        if (a.compareTo(b) > 0) { trace(b, a, emit); return; }
        int[] p = {a.x, a.y, a.z}, delta = {b.x - a.x, b.y - a.y, b.z - a.z};
        int[] done = new int[3];
        long steps = 0;
        for (int v : delta) steps += Math.abs((long) v);
        if (steps > SlabPlanner.MAX_WRITES) throw new IllegalArgumentException("budget");
        emit.accept(a);
        while (steps-- > 0) {
            int axis = -1;
            for (int i = 0; i < 3; i++) {
                if (done[i] == Math.abs(delta[i])) continue;
                if (axis < 0 || (2L * done[i] + 1) * Math.abs(delta[axis])
                        < (2L * done[axis] + 1) * Math.abs(delta[i])) axis = i;
            }
            p[axis] += Integer.signum(delta[axis]);
            done[axis]++;
            emit.accept(new BridgeRod(p[0], p[1], p[2]));
        }
    }
}
