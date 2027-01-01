package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.*;
import static com.plot.plugin.bridge.BridgeProject.*;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class BridgeMembersStationTest {
    @Test
    void curvedAnchorAndStationUseConsistentArcLength() {
        var alignment = new Alignment(Space.WORLD_XZ, -250, 0, 0, 250,
            new BridgePath.Shape(List.of(new BridgePath.Point(0, 0)), 60));
        var d = BeamSectionTest.design(PRESETS.get(SLAB), -250, 0, 0, 250)
            .edit("curve", alignment, 64, PRESETS.get(SLAB));
        var members = new BridgeMembers(d, List.of(), 0);
        for (int i = 0; i <= 10; i++) {
            double s = members.length * i / 10.0;
            var rod = members.anchor(s, 0, 64);
            double back = members.station(new BridgeSupports.Cell(rod.x(), rod.z()));
            assertTrue(Math.abs(back - s) <= 1.5,
                "station mismatch at " + s + ": " + back);
        }
    }
}