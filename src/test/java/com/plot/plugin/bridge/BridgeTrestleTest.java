package com.plot.plugin.bridge;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.plot.plugin.bridge.BeamSectionTest.*;
import static com.plot.plugin.bridge.BridgeProject.*;
import static org.junit.jupiter.api.Assertions.*;

final class BridgeTrestleTest {
    @Test void bentColumnsAndBracesFollowRealFootprints(@TempDir java.nio.file.Path dir) throws Exception {
        var store = new BridgeStore(dir, "trestle", "trestle.plot");
        var project = store.load();
        for (String id : TRESTLE_PRESETS) for (var a : List.of(BridgeCurveTest.bend(12),
                new Alignment(Space.WORLD_XZ, -20, 0, 20, 0))) {
            var d = Design.draft("trestle").edit("trestle", a, 64, PRESETS.get(id));
            project = project.add(d);
            var p = plan(d);
            if (d.section().trestle().brace() != BridgeTrestle.Brace.NONE) {
                assertTrue(p.count(Role.BRACE) > 0);
            }
            assertEquals(p.writes(), plan(d.edit("reverse", a.reversed(), 64, d.section())).writes());
            int posts = 0, beams = 0;
            for (var station : p.terrain().layout().stations()) {
                posts += station.feet().size() * d.section().trestle().height();
                beams += station.cap().size() * d.section().trestle().beamDepth();
            }
            assertEquals(posts, p.count(Role.BENT_POST));
            assertEquals(beams, p.count(Role.TRANSOM));
            BridgeSupports.assertWaveCover(p.writes().size(), BridgeSupports.waves(p));
        }
        store.save(project);
        assertEquals(project, store.load());
    }
}
