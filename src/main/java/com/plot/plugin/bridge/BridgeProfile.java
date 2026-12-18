package com.plot.plugin.bridge;

import java.util.ArrayList;
import java.util.List;

/** Start W is Design.elevation. Null profile means the legacy flat alignment.
 * Interior stations are stored as millionths of length for exact reversal and proportional edits. */
public record BridgeProfile(int endY, List<Control> controls) {
    public static final int SCALE = 1_000_000;
    public static final int MAX_CONTROLS = 62;

    public record Control(int fraction, int y) {
        public Control {
            if (fraction <= 0 || fraction >= SCALE) throw new IllegalArgumentException("profile_station");
            checkY(y);
        }
    }

    public BridgeProfile {
        checkY(endY);
        controls = List.copyOf(controls);
        if (controls.size() > MAX_CONTROLS) throw new IllegalArgumentException("budget");
        int previous = 0;
        for (var c : controls) {
            if (c.fraction <= previous) throw new IllegalArgumentException("profile_station");
            previous = c.fraction;
        }
    }

    private static void checkY(int y) {
        if (Math.abs((long) y) > 30_000_000) throw new IllegalArgumentException("bounds");
    }

    public BridgeProfile reversed(int startY) {
        var reversed = new ArrayList<Control>();
        for (var c : controls.reversed()) reversed.add(new Control(SCALE - c.fraction, c.y));
        return new BridgeProfile(startY, reversed);
    }

    void validate(int startY, double length) {
        checkY(startY);
        if (!Double.isFinite(length) || length <= 0) throw new IllegalArgumentException("profile_station");
        int previous = 0, y = startY;
        for (int i = 0; i <= controls.size(); i++) {
            int next = i == controls.size() ? SCALE : controls.get(i).fraction;
            int height = i == controls.size() ? endY : controls.get(i).y;
            double distance = length * (next - previous) / SCALE;
            if (distance < 1 && !controls.isEmpty()) throw new IllegalArgumentException("profile_station");
            if (Math.abs(height - y) > distance) throw new IllegalArgumentException("profile_grade");
            previous = next;
            y = height;
        }
    }

    double continuous(int startY, double ratio) {
        if (!Double.isFinite(ratio) || ratio < 0 || ratio > 1)
            throw new IllegalArgumentException("profile_station");
        double position = ratio * SCALE;
        int previous = 0, y = startY;
        for (var c : controls) {
            if (position <= c.fraction) return y + (c.y - y) * ((position - previous) / (c.fraction - previous));
            previous = c.fraction;
            y = c.y;
        }
        return y + (endY - y) * ((position - previous) / (SCALE - previous));
    }
}
