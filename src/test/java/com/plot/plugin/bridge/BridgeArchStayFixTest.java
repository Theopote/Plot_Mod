package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSpans.Mark;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.plot.plugin.bridge.BeamSectionTest.design;
import static com.plot.plugin.bridge.BeamSectionTest.plan;
import static com.plot.plugin.bridge.BridgeProject.*;
import static org.junit.jupiter.api.Assertions.*;

/** BC-01 / BC-06 regressions: swapped multi-span arches and wide diamond towers. */
final class BridgeArchStayFixTest {

    @Test
    void swappedCustomMultiSpanArchStillPlans() {
        var base = PRESETS.get(ARCH_PRESETS.getFirst());
        // AUTO support requires Section.spanCount == 1; custom BridgeSpans still yields multi-bay arches.
        var multi = new Section(Structure.ARCH, 1, base.width(), base.thickness(), base.materials(),
            null, null, PRESETS.get(WALL).support(), base.abutment(), null, null, base.arch());
        var equal = BridgeSpans.equal(2, List.of());
        var marks = new ArrayList<>(equal.marks());
        marks.set(1, new Mark(marks.get(1).id(), 300000, false));
        var asymmetric = new BridgeSpans(marks, List.of());
        // x1 > x2 triggers BridgeSpans.swapped — ArchPlanner must mirror pier centers.
        var alignment = new Alignment(Space.WORLD_XZ, 80, 0, 0, 0);
        var d = Design.draft("swapped-arch")
            .edit("swapped-arch", alignment, 64, multi, null, asymmetric);
        assertTrue(BridgeSpans.swapped(d));
        assertTrue(BridgeSpans.custom(d));
        assertEquals(2, BridgeSpans.count(d));
        var planned = assertDoesNotThrow(() -> plan(d));
        assertTrue(planned.count(Role.ARCH_RING) > 0);
        assertTrue(planned.count(Role.PIER) > 0);
    }

    @Test
    void wideDiamondTowerDoesNotFalseBounds() {
        var diamond = new BridgeStay(BridgeStay.Tower.DIAMOND, BridgeStay.Pattern.FAN, 16, 3);
        var lane = new BridgeCrossSection.Band(BridgeCrossSection.Kind.TRAVEL, 18, "minecraft:smooth_stone");
        var margin = new BridgeCrossSection.Band(BridgeCrossSection.Kind.EDGE, 3, "minecraft:stone_bricks");
        var cross = new BridgeCrossSection(BridgeCrossSection.Use.ROAD, List.of(margin, lane, margin));
        var support = new SupportSpec(LayoutMode.MANUAL, 0, Pier.SINGLE, 3, 3, 0, 24, 3, 1,
            "minecraft:stone_bricks", "minecraft:gray_concrete", true);
        var abut = new AbutmentSpec(AbutmentPlacement.BOTH, AbutmentType.STRAIGHT_WALL,
            24, 2, "minecraft:stone_bricks");
        var materials = java.util.Map.of(
            Role.DECK_SURFACE, "minecraft:smooth_stone",
            Role.DECK_BODY, "minecraft:stone_bricks",
            Role.TOWER, "minecraft:light_gray_concrete",
            Role.STAY, "minecraft:iron_bars");
        var wide = new Section(Structure.STAYED, 2, 24, 2, materials,
            null, null, support, abut, null, cross, null, null, null, diamond, null, null, null);
        var d = design(wide, 0, 0, 56, 0);
        var planned = assertDoesNotThrow(() -> plan(d));
        assertTrue(planned.count(Role.TOWER) > 0);
    }
}
