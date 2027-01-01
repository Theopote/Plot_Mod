package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.*;
import static com.plot.plugin.bridge.BridgeProject.*;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class BridgeGradeAbutmentTest {
    @Test
    void reversedGradedWingWallAbutmentsMatchForwardWrites() {
        assertReversedMatches(AbutmentType.WING_WALL, WingSpec.DEFAULTS, null);
    }

    @Test
    void reversedGradedSteppedAbutmentsMatchForwardWrites() {
        assertReversedMatches(AbutmentType.STEPPED, null, StepSpec.DEFAULTS);
    }

    private static void assertReversedMatches(AbutmentType type, WingSpec wing, StepSpec step) {
        var slab = PRESETS.get(SLAB);
        var abutment = new AbutmentSpec(AbutmentPlacement.BOTH, type, (int) slab.width(), 2,
            "minecraft:stone_bricks", wing, step);
        var section = new Section(slab.structure(), slab.spanCount(), slab.width(), slab.thickness(),
            slab.materials(), null, null, null, abutment, null, null, null, null, null, null, null, null, null);
        var fwd = Design.draft("grade-fwd").edit("grade-fwd",
            new Alignment(Space.WORLD_XZ, 0, 0, 32, 0), 64, section, new BridgeProfile(68, List.of()));
        var rev = Design.draft("grade-rev").edit("grade-rev",
            new Alignment(Space.WORLD_XZ, 32, 0, 0, 0), 68, section, new BridgeProfile(64, List.of()));
        var pFwd = BeamSectionTest.plan(fwd);
        var pRev = BeamSectionTest.plan(rev);
        assertTrue(pFwd.count(Role.ABUTMENT_BODY) > 0);
        assertEquals(pFwd.writes(), pRev.writes(),
            "reversed graded " + type + " abutments must produce identical writes");
    }
}