package com.plot.plugin.bridge;

import java.util.Objects;

/** Solid haunches only. Spread is the lateral separation of the two upper arm centers. */
public record BridgeFrame(Kind kind, int minimum, int maximum, int transition,
                          int legHeight, int legWidth, int legDepth, int spread) {
    public enum Kind { STRAIGHT, V, PORTAL }

    public BridgeFrame {
        Objects.requireNonNull(kind);
        if (minimum < 1 || maximum <= minimum || maximum > 32 || transition < 2 || transition > 256
                || legHeight < 2 || legHeight > 32 || legWidth < 1 || legWidth > 16 || legDepth < 1 || legDepth > 16
                || spread < 0 || spread > 64 || kind == Kind.STRAIGHT && spread != 0
                || kind != Kind.STRAIGHT && spread < legWidth + 3
                || kind == Kind.V && (spread > 2 * (legHeight - 1) || legHeight < 4))
            throw new IllegalArgumentException("frame_size");
    }

    double depthAt(double distance) {
        double q = Math.clamp(1 - distance / transition, 0, 1);
        return minimum + (maximum - minimum) * q * q * (3 - 2 * q);
    }

    int belowDeck() { return maximum + legHeight; }
}
