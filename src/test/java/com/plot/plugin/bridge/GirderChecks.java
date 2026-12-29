package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgePlacementPlan.Write;
import com.plot.infrastructure.event.block.GhostBlockManager;
import java.nio.file.Files;
import java.util.*;
import static com.plot.plugin.bridge.BridgeProject.*;
import static com.plot.plugin.bridge.SlabChecks.*;

final class GirderChecks {
    private static final String GRAY = "minecraft:gray_concrete";
    private static final Alignment AXIS = new Alignment(Space.WORLD_XZ, 0, 0, 10, 0);

    private static class Probe implements SlabPlanner.Site {
        int calls;
        public String verifyMaterial(String state) {
            calls++;
            if (!Set.of(GRAY, SURFACE, "minecraft:stone_bricks").contains(state))
                throw new IllegalArgumentException("material");
            return state;
        }
        public void checkColumn(int x, int z, int bottom, int top) {
            calls++;
            if (bottom < -64 || top > 320) throw new IllegalArgumentException("bounds");
        }
    }

    private static Design beam(String id) {
        return BASE.edit("test", AXIS, 64, PRESETS.get(id));
    }

    private static Design along(Design d, double x, double z, double endX, double endZ) {
        return d.edit(d.name(), new Alignment(Space.WORLD_XZ, x, z, endX, endZ), 64, d.section());
    }

    private static Design box(int deck, Box box) {
        return BASE.edit("box", AXIS, 64, new Section(Structure.BEAM_BOX, 1, deck, 2,
            PRESETS.get(BOX).materials(), box, null));
    }

    private static BridgePlacementPlan generate(Design d) {
        return BridgePlanner.plan(d, key(d), JOB, new Probe());
    }

    private record Cell(int x, int z) {}
    private static Set<Cell> layer(BridgePlacementPlan plan, int y) {
        Set<Cell> cells = new HashSet<>();
        for (Write w : plan.writes()) if (w.y() == y) check(cells.add(new Cell(w.x(), w.z())));
        return cells;
    }

    private static int components(Set<Cell> cells) {
        var queue = new ArrayDeque<Cell>();
        int n = 0;
        while (!cells.isEmpty()) {
            n++;
            queue.add(cells.iterator().next());
            while (!queue.isEmpty()) {
                Cell c = queue.remove();
                if (!cells.remove(c)) continue;
                queue.add(new Cell(c.x+1,c.z));
                queue.add(new Cell(c.x-1,c.z));
                queue.add(new Cell(c.x,c.z+1));
                queue.add(new Cell(c.x,c.z-1));
            }
        }
        return n;
    }

    static void slab() {
        var writes = generate(beam(SLAB)).writes();
        check(writes.size() == 140);
        for (int x=0; x<10; x++) for (int z=-3; z<=3; z++) {
            check(writes.contains(new Write(x,63,z,SURFACE)));
            check(writes.contains(new Write(x,62,z,"minecraft:stone_bricks")));
        }
    }

    static void legacy() throws Exception {
        var store = new BridgeStore(Files.createTempDirectory("legacy"), "id", "old.plot");
        String json = """
            {"schemaVersion":1,"bridges":[{"id":"4c8a10b1-21e3-4a55-b522-aa11bbccdd99","revision":3,
            "name":"old","alignment":{"space":"WORLD_XZ","x1":0,"z1":0,"x2":10,"z2":0},"elevation":64,
            "section":{"structure":"BEAM_SLAB","spanCount":1,"bandWidth":7,"thickness":2,
            "materials":{"DECK_SURFACE":"minecraft:smooth_stone","DECK_BODY":"minecraft:stone_bricks"}}}]}
            """;
        Files.writeString(store.file(), json);
        var old = store.load();
        check(Files.readString(store.file()).equals(json));
        check(generate(old.bridges().getFirst()).writes().equals(generate(beam(SLAB)).writes()));
        store.save(old);
        check(!Files.readString(store.file()).contains("box") && store.load().equals(old));
        var all = old.add(beam(BOX)).add(beam(TWIN).copy("second"));
        store.save(all);
        check(store.load().equals(all));
    }

    static void roles() {
        var original = beam(SLAB);
        for (String id : List.of(SLAB, BOX, TWIN)) {
            var d = original.applyPreset(id);
            check(d.id().equals(original.id()) && d.name().equals(original.name()) && d.alignment().equals(AXIS)
                && d.elevation()==64 && d.revision()==original.revision()+1);
            check(d.section().materials().size() == (id.equals(SLAB) ? 2 : 3));
        }
        reject("material", () -> new Section(Structure.BEAM_BOX,1,11,2,original.section().materials(),
            new Box(7,4,true,1),null));
    }

    static void solid() {
        var p = generate(box(11,new Box(7,4,false,0)));
        check(p.writes().size()==500);
        for (int y=58;y<=61;y++) check(layer(p,y).size()==70);
    }

    static void hollow() {
        var p = generate(beam(BOX));
        check(p.writes().size()==400);
        for (int x=0;x<10;x++) for (int z=-3;z<=3;z++) for (int y=58;y<=61;y++)
            check(p.writes().contains(new Write(x,y,z,GRAY)) == (y==58 || y==61 || Math.abs(z)==3));
    }

    static void noAir() {
        var d = beam(BOX);
        var p = BridgePlanner.plan(d,key(d),JOB,new Probe() {
            public void checkColumn(int x,int z,int bottom,int top) {
                check(Math.abs(z)>2 || bottom>=61 || top<=59);
            }
        });
        check(p.writes().stream().noneMatch(w -> w.state().equals("minecraft:air")));
    }

    static void twins() {
        var p = generate(beam(TWIN));
        check(p.writes().size()==380);
        for (int y=58;y<=61;y++) {
            var cells = layer(p,y);
            for (var c : cells) check(Math.abs(c.z)>=2 && cells.contains(new Cell(c.x,-c.z)));
            check(components(cells)==2);
        }
    }

    static void webs() {
        var p = generate(beam(TWIN));
        for (int y=58;y<=61;y++) for (int x=0;x<10;x++) for (int z=-5;z<=5;z++)
            check(p.writes().contains(new Write(x,y,z,GRAY)) ==
                (Math.abs(z)==3 || (y==58 || y==61) && Math.abs(z)>=2 && Math.abs(z)<=4));
    }

    static void anglesConnected() {
        for (double angle : new double[]{0,30,45,60,73.6,90,145}) for (String id : List.of(BOX,TWIN)) {
            double a = Math.toRadians(angle);
            var p = generate(along(beam(id),0,0,angle==90 ? 0 : 30*Math.cos(a),30*Math.sin(a)));
            if (angle != 0 && angle != 90 && id.equals(TWIN)) {
                double tolerance = (Math.abs(Math.sin(a)) + Math.abs(Math.cos(a))) / 2;
                for (Cell cell : layer(p,60)) {
                    double u = (cell.z + .5) * Math.cos(a) - (cell.x + .5) * Math.sin(a);
                    check(Math.abs(Math.abs(u) - 3) <= .5 + tolerance + 1e-9);
                }
            }
            for (int y=58;y<=61;y++) check(components(layer(p,y)) ==
                (id.equals(TWIN) || y==59 || y==60 ? 2 : 1));
        }
    }

    static void reversed() {
        for (String id : List.of(BOX,TWIN)) {
            var a = generate(along(beam(id),-3.2,5.5,17.4,-7));
            var b = generate(along(beam(id),17.4,-7,-3.2,5.5));
            check(a.writes().equals(b.writes()) && a.writeHash().equals(b.writeHash()));
        }
    }

    static void fractional() {
        var p = generate(along(beam(BOX),-7.25,-8.25,2.5,-8.25));
        check(layer(p,61).size()==77 && layer(p,61).contains(new Cell(-8,-12)));
    }

    static void parity() {
        for (int width : new int[]{10,11,12}) {
            var p = generate(box(width,new Box(6,4,true,1)));
            var deck = layer(p,62);
            var girder = layer(p,61);
            check(deck.size()==width*10 && girder.size()==60);
            check(Math.abs(deck.stream().mapToInt(Cell::z).average().orElseThrow()
                -girder.stream().mapToInt(Cell::z).average().orElseThrow())<=0.5);
        }
    }

    static void contact() {
        for (String id : List.of(BOX,TWIN)) {
            var p = generate(along(beam(id),-10.3,7,27,-12.4));
            check(layer(p,62).containsAll(layer(p,61)));
            check(layer(p,61).containsAll(layer(p,60)) && layer(p,58).containsAll(layer(p,59)));
        }
    }

    static void invalid() {
        reject("box_width", () -> box(7,new Box(7,4,true,1)));
        reject("wall", () -> new Box(7,4,true,2));
        reject("spacing", () -> new Twin(3,1,3,4));
        reject("flange", () -> new Twin(6,2,3,4));
        reject("twin_height", () -> new Twin(6,1,3,2));
        reject("separation", () -> generate(along(box(11,new Box(4,4,true,1)),0,0,10,10)));
    }

    static void combinedBudget() {
        var d = along(beam(BOX),0,0,1700,0);
        var site = new Probe();
        reject("budget", () -> BridgePlanner.plan(d,key(d),JOB,site));
        check(site.calls==0);
    }

    static void minimumY() {
        var d = beam(TWIN);
        reject("bounds", () -> generate(d.edit("low",AXIS,-60,d.section())));
        check(layer(generate(d.edit("ok",AXIS,-58,d.section())),-64).size()==60);
    }

    static void girderMaterial() {
        var s = PRESETS.get(TWIN);
        var m = new EnumMap<>(s.materials());
        m.put(Role.MAIN_GIRDER,"minecraft:sand");
        var bad = new Section(s.structure(),1,11,2,m,null,s.twin());
        reject("material", () -> generate(BASE.edit("bad",AXIS,64,bad)));
    }

    static void unique() {
        for (String id : List.of(BOX,TWIN)) {
            var p = generate(along(beam(id),0,0,27,27));
            var cells = new HashSet<List<Integer>>();
            for (Write w : p.writes()) check(cells.add(List.of(w.x(),w.y(),w.z())));
        }
    }

    static void expired() {
        var preview = new BridgePreview(GhostBlockManager.createIsolatedForTest());
        var d = beam(BOX);
        preview.publish(BridgePlanner.plan(d,key(d),preview.begin(),new Probe()),key(d));
        var next = d.edit(d.name(),AXIS,64,box(11,new Box(7,5,true,1)).section());
        check(!BridgePlanner.algorithm(next.section()).equals(BridgePlanner.algorithm(d.section())));
        reject("expired", () -> preview.require(key(next)));
    }

    static void pipeline() {
        for (String id : List.of(SLAB,BOX,TWIN)) new PipelineChecks(beam(id),new Probe()).samePlan();
    }
    public static void main(String[] args) throws Exception {
        slab(); System.out.println("G201 passed");
        legacy(); System.out.println("G202 passed");
        roles(); System.out.println("G203 passed");
        solid(); System.out.println("G204 passed");
        hollow(); System.out.println("G205 passed");
        noAir(); System.out.println("G206 passed");
        twins(); System.out.println("G207 passed");
        webs(); System.out.println("G208 passed");
        anglesConnected(); System.out.println("G209 passed");
        reversed(); System.out.println("G210 passed");
        fractional(); System.out.println("G211 passed");
        parity(); System.out.println("G212 passed");
        contact(); System.out.println("G213 passed");
        invalid(); System.out.println("G214 passed");
        combinedBudget(); System.out.println("G215 passed");
        minimumY(); System.out.println("G216 passed");
        girderMaterial(); System.out.println("G217 passed");
        unique(); System.out.println("G218 passed");
        expired(); System.out.println("G219 passed");
        pipeline(); System.out.println("G220 passed");
    }
}
