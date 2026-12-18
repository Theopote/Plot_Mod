package com.plot.plugin.bridge;

/** Rise is measured from springing to crown. All dimensions are in blocks. */
public record BridgeArch(Shape shape, Web web, int rise, int thickness, int ribWidth, boolean paired, int spacing) {
    public enum Shape { PARABOLA, CIRCULAR, SEMI_ELLIPSE }
    public enum Web { SOLID, POSTS, HANGERS }

    public BridgeArch {
        if (shape == null || web == null || rise < 3 || rise > 128 || thickness < 1 || thickness > 8
                || ribWidth < 1 || ribWidth > 64 || spacing < 3 || spacing > 64
                || web == Web.HANGERS && !paired) throw new IllegalArgumentException("arch_size");
    }

    boolean through() { return web == Web.HANGERS; }

    int belowDeck() { return through() ? 0 : rise + thickness; }

    double height(double station, double length) {
        if (!Double.isFinite(length) || !Double.isFinite(station) || length <= 0 || station < 0 || station > length
                || shape == Shape.CIRCULAR && rise > length / 2) throw new IllegalArgumentException("arch_size");
        double product = station * (length - station);
        return switch (shape) {
            case PARABOLA -> 4 * rise * product / (length * length);
            case SEMI_ELLIPSE -> 2 * rise * Math.sqrt(product) / length;
            case CIRCULAR -> {
                // Rationalized circular segment avoids cancellation for shallow rises.
                double offset = length * length / (8 * rise) - rise / 2.0;
                yield product == 0 ? 0 : product / (Math.sqrt(offset * offset + product) + offset);
            }
        };
    }
}
