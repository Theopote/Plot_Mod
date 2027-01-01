package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.*;

/** Explicit draft edit only. Never moves an endpoint, span mark or clearance zone. */
final class BridgePathFit {
    private BridgePathFit() {}

    static boolean applicable(Design d) {
        if (d == null || d.alignment() == null) return false;
        var s = d.section();
        return s.arch() != null || s.truss() != null || s.stay() != null || s.frame() != null
            || s.cover() != null || (s.support() != null && !BridgeSpans.custom(d));
    }

    static Section fit(Design d) {
        if (!applicable(d)) throw new IllegalArgumentException("span_no_solution");
        var s = d.section();
        var arch = s.arch();
        var truss = s.truss();
        var stay = s.stay();
        var frame = s.frame();
        var cover = s.cover();
        var support = s.support();
        int count = s.spanCount();
        double length = BridgePath.constructionLength(d.alignment(), s.width());
        int n = BridgeSpans.count(d);
        if (n < 1 || n > BridgeProject.MAX_SPANS) throw new IllegalArgumentException("spans");
        double min = length, max = 0;
        for (int i = 1; i <= n; i++) {
            double span = length * (BridgeSpans.ratio(d, i, n) - BridgeSpans.ratio(d, i - 1, n));
            min = Math.min(min, span);
            max = Math.max(max, span);
        }
        if (arch != null) {
            int depth = s.abutment() != null && s.abutment().enabled() ? s.abutment().depth() : 0;
            double clear = length - 2 * depth;
            arch = new BridgeArch(arch.shape(), arch.web(), Math.clamp(Math.round(clear / 5), arch.thickness() + 2, 128),
                arch.thickness(), arch.ribWidth(), arch.paired(), Math.min(arch.spacing(), (int) (clear / 2)));
        } else if (truss != null) {
            int trussH = Math.clamp((int) Math.round(min / 6.0), 5, 14);
            int low = Math.max(1, (int) Math.ceil(max / (6 * trussH)));
            int high = Math.min(32, (int) Math.floor(min / (2 * Math.max(4, 2 * truss.webWidth() + 1))));
            if (high < low) throw new IllegalArgumentException("truss_size");
            truss = new BridgeTruss(truss.pattern(), truss.placement(), trussH,
                2 * Math.clamp(Math.round(min / 12), low, high), truss.chordWidth(), truss.webWidth(), truss.overhead());
        } else if (stay != null && stay.suspension() == null) {
            double reach = min - 3;
            if (n == 3) reach = Math.min(reach, length * (BridgeSpans.ratio(d, 2, n) - BridgeSpans.ratio(d, 1, n)) / 2 - 1.5);
            int towerH = Math.clamp((int) Math.round(reach * 0.65), 10, 40);
            int stayCnt = Math.min(Math.min(8, towerH / 2), (int) Math.floor((reach + 1e-9) / 3));
            if (stayCnt < 2) throw new IllegalArgumentException("stay_size");
            stay = new BridgeStay(stay.tower(), stay.pattern(), towerH, stayCnt);
        } else if (stay != null) {
            if (n != 3) throw new IllegalArgumentException("suspension_size");
            var cable = stay.suspension();
            double main = length * (BridgeSpans.ratio(d, 2, n) - BridgeSpans.ratio(d, 1, n));
            int towerH = Math.clamp((int) Math.round(main * 0.52), 10, 40);
            int sag = Math.clamp((int) Math.round(main / 6.0), 2, Math.max(2, Math.min(towerH - 4, (int) (main / 2))));
            int spacing = Math.clamp(Math.round(main / 5), 4, 24);
            if (main < 12) spacing = 3;
            stay = new BridgeStay(stay.tower(), stay.pattern(), towerH, 0, new BridgeSuspension(
                sag, spacing, cable.anchorHeight(), cable.anchorWidth(), cable.anchorDepth()));
        } else if (frame != null) {
            frame = new BridgeFrame(frame.kind(), frame.minimum(), frame.maximum(), Math.clamp(Math.round(min / 4), 2, 256),
                frame.legHeight(), frame.legWidth(), frame.legDepth(), frame.spread());
        } else if (cover == null && support != null && !BridgeSpans.custom(d)) {
            int pitch = support.mode() == LayoutMode.AUTO ? support.preferredSpan() : s.trestle() == null ? 16 : 8;
            count = Math.clamp(Math.round(length / pitch), s.trestle() == null ? 1 : 2, BridgeProject.MAX_SPANS);
            support = new SupportSpec(LayoutMode.MANUAL, 0, support.type(), support.width(), support.depth(),
                support.spacing(), support.capWidth(), support.capDepth(), support.capHeight(), support.capMaterial(),
                support.pierMaterial(), support.allowWater());
        }
        if (cover != null) cover = new BridgeCover(cover.gabled(), cover.height(), Math.clamp(Math.round(length / 6), 3, 20),
            cover.rise(), cover.walls(), cover.post(), cover.roof());
        var result = new Section(s.structure(), count, s.width(), s.thickness(), s.materials(), s.box(), s.twin(),
            support, s.abutment(), s.approach(), s.crossSection(), arch, frame, truss, stay, s.trestle(), cover, s.decor());
        BridgePlanner.prepare(d.edit(d.name(), d.alignment(), d.elevation(), result));
        return result;
    }

    /**
     * Automatically adapts preset span/stay/truss/arch/cover proportions to the active path
     * when the raw preset would fail scale validation, leaving already-valid presets untouched.
     */
    static Section autoFitIfNeeded(Design d) {
        if (d == null || d.alignment() == null) return d == null ? null : d.section();
        try {
            BridgePlanner.prepare(d);
            return d.section();
        } catch (IllegalArgumentException mismatch) {
            if (!applicable(d)) return d.section();
            try {
                return fit(d);
            } catch (IllegalArgumentException unsolvable) {
                return d.section();
            }
        }
    }
}
