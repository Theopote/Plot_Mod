package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static com.plot.plugin.bridge.BridgeProject.*;
import static org.junit.jupiter.api.Assertions.*;

final class BeamSectionTest {
    static Design design(Section section, double x, double z, double u, double v) {
        return Design.draft("beam").edit("beam", new Alignment(Space.WORLD_XZ, x, z, u, v), 64, section);
    }

    static BridgePlacementPlan plan(Design d) {
        return BridgePlanner.plan(d, SlabChecks.key(d), SlabChecks.JOB, new ApproachChecks.LandSite());
    }

    @Test void originalPresetsHaveStableWrites() {
        for (var id : List.of(SLAB, BOX, TWIN)) {
            var d = design(PRESETS.get(id), -10, -5, 10, -5);
            var result = plan(d);
            assertEquals(switch (id) {
                case SLAB -> "4c43b1c8cadb4a6ca8603df4203ab7e81fc74e5e8e7d1da4b725c863193e14df";
                case BOX -> "0f6cf01f38e686e95bb5c530fe5b01bf9e880aac2fceaab86aff5c81b644b31c";
                case TWIN -> "6ca6d6137faed2f7ae5805d6c0c9b5e44fecf8bf685737527170113b49b986f3";
                default -> throw new AssertionError();
            }, result.writeHash());
            assertEquals(result.writes(), plan(design(d.section(), 10, -5, -10, -5)).writes());
        }
    }

    @Test void identicalMaterialsDoNotMergeRoles() {
        for (var id : List.of(SLAB, BOX, TWIN)) {
            var s = PRESETS.get(id);
            var same = new EnumMap<Role, String>(Role.class);
            s.materials().keySet().forEach(role -> same.put(role, "minecraft:stone"));
            var section = new Section(s.structure(), 1, s.width(), s.thickness(), same, s.box(), s.twin());
            var design = design(section, -10, -5, 10, -5);
            var levels = BridgePlanner.BeamLevels.of(design);
            var result = plan(design);
            assertEquals(64, levels.walkY());
            assertEquals(62, levels.deckUnderside());
            assertEquals(result.writes().stream().mapToInt(BridgePlacementPlan.Write::y).min().orElseThrow(),
                levels.bearingY());
            assertEquals((int) s.width() * 20, result.count(Role.DECK_SURFACE));
            assertEquals(result.count(Role.DECK_SURFACE), result.count(Role.DECK_BODY));
            assertEquals(result.writes().size() - 2 * result.count(Role.DECK_SURFACE),
                result.count(Role.MAIN_GIRDER));
            assertEquals(!id.equals(SLAB), result.count(Role.MAIN_GIRDER) > 0);
        }
    }
}
