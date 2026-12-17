package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeCrossSection.*;
import com.plot.plugin.bridge.BridgeProject.*;
import java.nio.file.Files;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.plot.plugin.bridge.BeamSectionTest.*;
import static com.plot.plugin.bridge.BridgeProject.*;
import static org.junit.jupiter.api.Assertions.*;

final class CrossSectionTest {
    private static final Band LEFT = new Band(Kind.WALK, 2, "minecraft:stone");
    private static final Band ROAD = new Band(Kind.TRAVEL, 4, "minecraft:gray_concrete");
    private static final Band RIGHT = new Band(Kind.EDGE, 1, "minecraft:stone_bricks");
    private static final BridgeCrossSection CROSS = new BridgeCrossSection(Use.ROAD, List.of(LEFT, ROAD, RIGHT));

    static Section section(BridgeCrossSection cross) {
        return new Section(Structure.BEAM_SLAB, 1, 7, 2, PRESETS.get(SLAB).materials(),
            null, null, null, null, null, cross);
    }

    @Test void cardinalWidthAndDirection() {
        for (boolean reverse : List.of(false, true)) {
            var d = design(section(CROSS), reverse ? 10 : -10, -5, reverse ? -10 : 10, -5);
            var p = plan(d);
            var counts = new HashMap<String, Integer>();
            for (var w : p.writes()) {
                if (w.y() != 63) continue;
                int index = reverse ? w.z() + 8 : -2 - w.z();
                assertTrue(index >= 0 && index < 7);
                assertEquals((index < 2 ? LEFT : index < 6 ? ROAD : RIGHT).material(), w.state());
                counts.merge(w.state(), 1, Integer::sum);
            }
            assertEquals(Map.of(LEFT.material(), 40, ROAD.material(), 80, RIGHT.material(), 20), counts);
        }
    }

    @Test void partitionPreservesTheDeckAtEveryAngle() {
        for (int angle : List.of(0, 30, 45, 60, 90)) {
            double a = Math.toRadians(angle);
            double x = -37.25, z = -68.5;
            double u = angle == 90 ? x : x + 20 * Math.cos(a), v = z + 20 * Math.sin(a);
            var original = plan(design(PRESETS.get(SLAB), x, z, u, v));
            for (boolean reverse : List.of(false, true)) {
                var result = plan(reverse ? design(section(CROSS), u, v, x, z) : design(section(CROSS), x, z, u, v));
                assertEquals(original.writes().size(), result.writes().size());
                for (int i = 0; i < result.writes().size(); i++) {
                    var base = original.writes().get(i);
                    var actual = result.writes().get(i);
                    assertEquals(new BridgePlacementPlan.Write(base.x(), base.y(), base.z(),
                        base.y() == 63 ? actual.state() : base.state()), actual);
                }
                for (Band band : CROSS.bands())
                    assertTrue(result.writes().stream().anyMatch(w -> w.y() == 63 && w.state().equals(band.material())));
            }
        }
    }

    @Test void invalidBandsAndUnverifiedMaterialAreRejectedBeforeProbing() {
        assertThrows(IllegalArgumentException.class, () -> new Band(Kind.WALK, 0, "minecraft:stone"));
        assertThrows(IllegalArgumentException.class, () -> new BridgeCrossSection(Use.FOOT, List.of(RIGHT)));
        assertThrows(IllegalArgumentException.class, () -> section(new BridgeCrossSection(Use.GENERAL, List.of(LEFT))));
        var bad = new BridgeCrossSection(Use.RAIL_BED, List.of(new Band(Kind.TRAVEL, 7, "minecraft:sand")));
        var d = design(section(bad), 0, 0, 12, 0);
        var site = new ApproachChecks.LandSite() {
            @Override public void checkColumn(int x, int z, int bottom, int top) { fail("unverified material"); }
        };
        assertThrows(IllegalArgumentException.class, () -> BridgePlanner.plan(d, SlabChecks.key(d), SlabChecks.JOB, site));
    }

    @Test void roundTripKeepsLegacySchemaAndExplicitBands(@TempDir java.nio.file.Path directory) throws Exception {
        var store = new BridgeStore(directory, "cross", "cross.plot");
        store.load();
        var legacy = design(PRESETS.get(SLAB), 0, 0, 20, 0);
        store.save(BridgeProject.empty().add(legacy));
        assertFalse(Files.readString(store.file()).contains("crossSection"));
        var all = store.load().add(design(section(CROSS), 0, 0, 20, 0));
        store.save(all);
        var restored = store.load();
        assertEquals(all, restored);
        for (int i = 0; i < 2; i++)
            assertEquals(plan(all.bridges().get(i)).writeHash(), plan(restored.bridges().get(i)).writeHash());
        assertNotEquals(BridgePlanner.algorithm(legacy.section()), BridgePlanner.algorithm(section(CROSS)));
    }
}
