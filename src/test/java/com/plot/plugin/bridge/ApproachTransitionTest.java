package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static com.plot.plugin.bridge.BeamSectionTest.*;
import static com.plot.plugin.bridge.BridgeProject.*;
import static org.junit.jupiter.api.Assertions.*;

final class ApproachTransitionTest {
    private static Section tapered(AbutmentType type, ApproachTargetMode mode) {
        var abut = type == null ? null : new AbutmentSpec(AbutmentPlacement.BOTH, type, 7, 2,
            "minecraft:cobblestone", type == AbutmentType.WING_WALL ? new WingSpec(4, 0, 1) : null,
            type == AbutmentType.STEPPED ? new StepSpec(2, 3, 2) : null);
        var approach = new ApproachSpec(ApproachPlacement.BOTH, 8, ApproachWidthMode.TAPERED,
            3, mode, mode == ApproachTargetMode.MANUAL ? 64.0 : null);
        return new Section(Structure.BEAM_SLAB, 1, 7, 2, PRESETS.get(SLAB).materials(), null, null,
            null, abut, approach);
    }

    @Test void centeredTransitionHasDeckAndOuterWidthsAndIsReversible() {
        var s = tapered(null, ApproachTargetMode.MANUAL);
        var forward = design(s, -12, -3, 12, -3);
        var foot = BridgeApproach.prepare(forward);
        var reverse = BridgeApproach.prepare(design(s, 12, -3, -12, -3));
        assertEquals(foot.start(), reverse.end());
        assertEquals(foot.end(), reverse.start());
        assertTrue(Collections.disjoint(foot.start(), foot.end()));
        for (int i = 0; i < 8; i++) {
            int x = -13 - i;
            var z = foot.start().stream().filter(c -> c.x() == x).mapToInt(BridgeSupports.Cell::z).summaryStatistics();
            assertEquals(7 - Math.round(4.0 * i / 7), z.getCount());
            assertEquals(z.getCount(), z.getMax() - z.getMin() + 1);
            assertTrue(Math.abs((z.getMin() + z.getMax() + 1) / 2.0 - (-2.5)) <= 0.5);
        }
    }

    @Test void everyAbutmentSharesTheFormalWalkProfile() {
        for (var type : AbutmentType.values()) {
            var d = design(tapered(type, ApproachTargetMode.MANUAL), -12, -3, 12, -3);
            var site = new ApproachChecks.LandSite();
            if (type == AbutmentType.STEPPED) {
                // At G=59 the lower step would be buried. Preserve that as a refusal case.
                site.height = c -> 59;
                var failure = assertThrows(BridgeSupports.Problem.class,
                    () -> BridgePlanner.plan(d, SlabChecks.key(d), SlabChecks.JOB, site));
                assertEquals("pier_blocked", failure.getMessage());
            }
            site.height = c -> 55;
            var analysis = ApproachChecks.analyze(d, site);
            assertTrue(analysis.ok(), type + " " + analysis.issue());
            var p = BridgePlanner.plan(d, SlabChecks.key(d), SlabChecks.JOB, site);
            assertFalse(p.hasFormalCuts());
            assertTrue(p.count(Role.ABUTMENT_BODY) > 0);
            assertTrue(p.count(Role.APPROACH_SURFACE) > 0);
            for (var diff : analysis.diffs())
                assertEquals(diff.targetWalkY(), p.terrain().approach().walkY().get(diff.cell()));
            p.terrain().verify(site);
        }
    }

    @Test void diagonalAutomaticTargetUsesTheSameSamples() {
        var d = design(tapered(null, ApproachTargetMode.AUTO_TERRAIN), -10, -10, 10, 10);
        var site = new ApproachChecks.LandSite();
        site.height = c -> c.x() < 0 ? 61 : 62;
        var analysis = ApproachChecks.analyze(d, site);
        assertTrue(analysis.ok());
        var p = BridgePlanner.plan(d, SlabChecks.key(d), SlabChecks.JOB, site);
        for (var diff : analysis.diffs())
            assertEquals(diff.targetWalkY(), p.terrain().approach().walkY().get(diff.cell()));
        assertEquals(62, analysis.start().targetWalkY());
        assertEquals(63, analysis.end().targetWalkY());
    }
}
