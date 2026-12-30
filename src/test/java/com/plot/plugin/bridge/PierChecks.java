package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import com.plot.plugin.bridge.BridgeSupports.Kind;
import com.plot.plugin.bridge.BridgeSupports.Problem;
import com.plot.plugin.bridge.BridgeSupports.Land;
import com.plot.plugin.bridge.BridgeSupports.Sample;
import com.plot.plugin.bridge.BridgePlacementPlan.Write;
import java.nio.file.Files;
import java.util.*;
import java.util.function.ToIntFunction;
import static com.plot.plugin.bridge.BridgeProject.*;
import static com.plot.plugin.bridge.SlabChecks.*;

final class PierChecks {
    private static final String CAP = "minecraft:red_concrete", POST = "minecraft:oak_planks";
    private static class LandSite implements Land {
        ToIntFunction<Cell> height = c -> 48;
        String soil = "minecraft:dirt";
        int reads;
        java.util.function.BiFunction<Cell,Integer,Sample> overlay = (c, y) -> null;
        public Sample probe(Cell c, int y) {
            reads++;
            Sample over = overlay.apply(c, y);
            if (over != null) return over;
            return y <= height.applyAsInt(c)
                ? Sample.of(Kind.SUPPORT_GROUND, soil) : Sample.air();
        }
        public String verifyMaterial(String state) {
            if (state.equals("minecraft:sand") || state.equals("minecraft:air"))
                throw new IllegalArgumentException("material");
            return state;
        }
        public void checkColumn(int x,int z,int bottom,int top) {
            check(bottom >= -64 && top <= 320 && top>bottom);
        }
    }
    private static SupportSpec spec(Pier type, boolean auto) {
        return new SupportSpec(auto ? LayoutMode.AUTO : LayoutMode.MANUAL,auto ? 24 : 0,
            type,switch(type) {case SINGLE -> 3; case DOUBLE -> 1; case WALL -> 5; case Y -> 2;},
            2,type==Pier.DOUBLE ? 4 : 0,7,2,1,CAP,POST);
    }
    private static Design bridge(String id, SupportSpec spec, int n, double length) {
        var s = PRESETS.get(id);
        var section = new Section(s.structure(),n,s.width(),s.thickness(),s.materials(),s.box(),s.twin(),spec);
        return BASE.edit("piers",new Alignment(Space.WORLD_XZ,0,0,length,0),64,section);
    }
    private static Design path(Design d, double x, double z, double u, double v) {
        return d.edit(d.name(),new Alignment(Space.WORLD_XZ,x,z,u,v),64,d.section());
    }
    private static Design standard(String id,Pier type) {
        return bridge(id,spec(type,false),2,48);
    }
    private static BridgePlacementPlan make(Design d,Land site) {
        return BridgePlanner.plan(d,key(d),JOB,site);
    }
    private static BridgePlacementPlan make(Design d) { return make(d,new LandSite()); }
    private static long count(BridgePlacementPlan p,String state) {
        return p.writes().stream().filter(w -> state.equals(w.state())).count();
    }
    static void disabled() {
        for (String id : List.of(SLAB,BOX,TWIN)) {
            var d = bridge(id,null,1,10);
            var p = make(d);
            check(p.terrain()==null && p.writes().size()==(id.equals(SLAB)?140:id.equals(BOX)?400:380));
            check(p.writes().equals(make(bridge(id,spec(Pier.SINGLE,false),1,10)).writes()));
        }
    }
    static void store() throws Exception {
        var store = new BridgeStore(Files.createTempDirectory("piers"),"id","old.plot");
        var project = store.load();
        for (String id : List.of(SLAB,BOX,TWIN)) project = project.add(bridge(id,null,1,10).copy(id));
        store.save(project);
        check(!Files.readString(store.file()).contains("support") && store.load().equals(project));
        for (Pier type : Pier.values()) project = project.add(standard(BOX,type).copy(type.name()));
        project = project.add(bridge(TWIN,spec(Pier.SINGLE,true),1,96).copy("auto"));
        store.save(project);
        check(store.load().equals(project));
    }
    static void automatic() {
        var d = bridge(BOX,spec(Pier.SINGLE,true),1,100);
        check(d.section().spans(d.alignment())==4);
        var stations = make(d).terrain().layout().stations();
        check(stations.size()==3);
        for (int i=1;i<4;i++)
            check(stations.get(i-1).feet().stream().mapToDouble(c->c.x()+.5).average().orElseThrow()==25*i);
    }
    static void manual() {
        var stations = make(bridge(SLAB,spec(Pier.SINGLE,false),3,96)).terrain().layout().stations();
        check(stations.size()==2 && stations.getFirst().feet().contains(new Cell(32,0))
            && stations.getLast().feet().contains(new Cell(64,0)));
    }
    static void stations() {
        for (int n=2;n<=8;n++) {
            var layout = make(bridge(SLAB,spec(Pier.WALL,false),n,96)).terrain().layout();
            check(layout.stations().size()==n-1);
            for (var st : layout.stations()) check(st.cap().stream().allMatch(c->c.x()>0 && c.x()<95));
        }
    }
    static void shortSpan() {
        var site = new LandSite();
        check(make(bridge(TWIN,spec(Pier.DOUBLE,true),1,8),site).terrain()==null && site.reads==0);
    }
    static void single() {
        var feet = make(standard(SLAB,Pier.SINGLE)).terrain().ground().keySet();
        check(feet.size()==6 && feet.contains(new Cell(23,-1)) && feet.contains(new Cell(24,1)));
    }
    static void twins() {
        var feet = make(standard(TWIN,Pier.DOUBLE)).terrain().ground().keySet();
        check(feet.size()==4);
        for (Cell c : feet) check(Math.abs(c.z())==2 && feet.contains(new Cell(c.x(),-c.z())));
    }
    static void wall() {
        var feet = make(standard(BOX,Pier.WALL)).terrain().ground().keySet();
        check(feet.size()==10 && feet.stream().allMatch(c->Math.abs(c.z())<=2));
    }
    private static void bearing(String id) {
        var p = make(standard(id,Pier.SINGLE));
        int top = id.equals(SLAB)?62:58;
        check(p.terrain().layout().top()==top && count(p,CAP)==14);
        for (int z : new int[]{-3,3}) {
            check(p.writes().contains(new Write(24,top-1,z,CAP)));
            check(p.writes().stream().anyMatch(w->w.y()==top && w.z()==z && w.x()==24));
        }
        for (Cell c : p.terrain().ground().keySet()) {
            check(p.writes().contains(new Write(c.x(),top-2,c.z(),POST)));
            check(p.writes().contains(new Write(c.x(),top-1,c.z(),CAP)));
        }
    }
    static void slabContact() { bearing(SLAB); }
    static void boxContact() { bearing(BOX); }
    static void twinContact() {
        bearing(TWIN);
        var narrow = new SupportSpec(LayoutMode.MANUAL,0,Pier.SINGLE,1,1,0,1,1,1,CAP,POST);
        reject("contact",()->make(bridge(TWIN,narrow,2,48)));
    }
    static void reverse() {
        for (var id : List.of(SLAB,BOX,TWIN)) for (var type : Pier.values()) {
            var d = bridge(id,spec(type,false),3,48);
            var a = make(path(d,-4.25,1.5,27,-30.75));
            var b = make(path(d,27,-30.75,-4.25,1.5));
            check(a.writes().equals(b.writes()) && a.terrain().equals(b.terrain()));
        }
    }
    static void coverage() {
        var spec = new SupportSpec(LayoutMode.MANUAL,0,Pier.DOUBLE,2,2,6,8,3,2,CAP,POST);
        var d = bridge(BOX,spec,2,48);
        var p = make(path(d,-10.25,-40,-10.25,-8));
        var station = p.terrain().layout().stations().getFirst();
        check(station.feet().equals(p.terrain().ground().keySet()) && station.cap().containsAll(station.feet()));
        check(station.feet().stream().allMatch(c->c.x()<0 && c.z()<0));
    }
    static void flat() {
        var p = make(standard(BOX,Pier.SINGLE));
        check(count(p,POST)==6*8);
        for (Cell c : p.terrain().ground().keySet()) {
            check(p.writes().contains(new Write(c.x(),49,c.z(),POST)));
            check(!p.writes().contains(new Write(c.x(),48,c.z(),POST)));
        }
    }
    static void steps() {
        var site = new LandSite();
        site.height = c -> 45 + c.z() + (c.x()==24 ? 2 : 0);
        var p = make(standard(TWIN,Pier.DOUBLE),site);
        for (Cell c : p.terrain().ground().keySet()) {
            int ground = site.height.applyAsInt(c);
            for (int y=ground;y<57;y++) check(p.writes().contains(new Write(c.x(),y,c.z(),POST))==(y>ground));
        }
        var blocked = new LandSite() {
            @Override public Sample probe(Cell c, int y) {
                return y == 57 ? Sample.of(Kind.PROTECTED, "minecraft:bedrock") : super.probe(c, y);
            }
        };
        reject("pier_blocked",()->make(standard(TWIN,Pier.DOUBLE),blocked));
    }
    static void missing() {
        var d = standard(BOX,Pier.SINGLE);
        var site = new LandSite();
        site.height = c -> -100;
        reject("no_ground",()->make(d,site));
        for (String code : List.of("chunk","pier_blocked")) reject(code,()->make(d,new LandSite(){
            public Sample probe(Cell c,int y) { throw new Problem(code,c); }
        }));
    }
    static void water() {
        var d = standard(BOX,Pier.SINGLE);
        var site = new LandSite() {
            public Sample probe(Cell c,int y) {
                if (y==50 && c.z()==0) return Sample.of(Kind.WATER_SOURCE,"minecraft:water");
                return super.probe(c,y);
            }
        };
        reject("pier_water",()->make(d,site));
        check(make(standard(TWIN,Pier.DOUBLE),site).terrain().ground().size()==4);
    }
    static void stale() {
        var d = standard(BOX,Pier.SINGLE);
        var site = new LandSite();
        var p = make(d,site);
        p.terrain().verify(site);
        var queue = new com.plot.infrastructure.event.block.BlockPlacementScheduler();
        var blocks = new HashMap<net.minecraft.util.math.BlockPos,String>();
        queue.setBlockWriterForTest((pos,value) -> { blocks.put(pos,value); return true; });
        BridgeSupports.Looking looking = (cell, y) -> {
            String value = blocks.getOrDefault(new net.minecraft.util.math.BlockPos(cell.x(), y, cell.z()), "minecraft:air");
            return value.equals("minecraft:air") ? null : value;
        };
        var job = new BridgeBuild(queue,new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key,boolean building) { return true; }
            public String before(net.minecraft.util.math.BlockPos pos) {
                return blocks.getOrDefault(pos,"minecraft:air");
            }
            public boolean observed(net.minecraft.util.math.BlockPos pos,String state) {
                return before(pos).equals(state);
            }
            public boolean safeToPlace(net.minecraft.util.math.BlockPos pos) {
                return p.terrain().safe(site, new Cell(pos.getX(), pos.getZ()), pos.getY(), looking);
            }
        },p.key(),"land");
        var history = new ArrayList<com.plot.core.command.Command>();
        job.start(p,JOB,history::add);
        queue.tickForTest();
        check(!blocks.isEmpty());
        site.soil = "minecraft:stone";
        for (int i=0;i<150 && queue.isBusy();i++) queue.tickForTest();
        check(!queue.isBusy() && !job.result().isFullSuccess() && history.size()==1);
        // Component order writes pier shafts first; stop after ground change without claiming full success.
        check(job.result().success() > 0 && job.result().success() < p.writes().size());
        history.getFirst().undo();
        for (int i=0;i<150 && queue.isBusy();i++) queue.tickForTest();
        check(!queue.isBusy() && blocks.values().stream().allMatch("minecraft:air"::equals));
        reject("terrain_changed",()->p.terrain().verify(site));
        check(!p.key().terrain().equals(make(d,site).key().terrain()));
        check(!p.terrain().safe(site,new Cell(24,0),49, looking));
        site.height = c -> 49;
        reject("terrain_changed",()->p.terrain().verify(site));
    }
    static void overlap() {
        reject("pier_overlap",()->make(bridge(BOX,spec(Pier.SINGLE,false),6,12)));
        reject("pier_overlap",()->make(bridge(BOX,spec(Pier.SINGLE,false),4,11)));
        var close = new SupportSpec(LayoutMode.MANUAL,0,Pier.DOUBLE,1,1,2,7,2,1,CAP,POST);
        reject("pier_overlap",()->make(path(bridge(BOX,close,2,40),0,0,30,30)));
    }
    static void budget() {
        reject("budget",()->make(bridge(BOX,spec(Pier.SINGLE,false),2,1700)));
        reject("terrain_budget",()->make(bridge(SLAB,spec(Pier.WALL,false),115,600)));
    }
    static void materials() {
        for (boolean cap : new boolean[]{true,false}) {
            var bad = new SupportSpec(LayoutMode.MANUAL,0,Pier.SINGLE,1,1,0,7,2,1,
                cap?"minecraft:sand":CAP,cap?POST:"minecraft:air");
            reject("material",()->make(bridge(SLAB,bad,2,48)));
            check(make(bridge(SLAB,bad,1,48)).terrain()==null);
        }
    }
    static void pipeline() {
        for (String id : List.of(SLAB,BOX,TWIN)) new PipelineChecks(standard(id,Pier.DOUBLE),new LandSite()).samePlan();
    }
    static void counts() {
        var d = standard(BOX,Pier.WALL);
        var p = make(d);
        check(count(p,CAP)==p.terrain().caps() && count(p,POST)==p.terrain().piers());
        check(BridgeRuntime.countGirders(p,d)==18*48);
        check(p.writes().size()==40*48+p.terrain().caps()+p.terrain().piers());
    }
    public static void main(String[] args) throws Exception {
        disabled(); System.out.println("P301 passed");
        store(); System.out.println("P302 passed");
        automatic(); System.out.println("P303 passed");
        manual(); System.out.println("P304 passed");
        stations(); System.out.println("P305 passed");
        shortSpan(); System.out.println("P306 passed");
        single(); System.out.println("P307 passed");
        twins(); System.out.println("P308 passed");
        wall(); System.out.println("P309 passed");
        slabContact(); System.out.println("P310 passed");
        boxContact(); System.out.println("P311 passed");
        twinContact(); System.out.println("P312 passed");
        reverse(); System.out.println("P313 passed");
        coverage(); System.out.println("P314 passed");
        flat(); System.out.println("P315 passed");
        steps(); System.out.println("P316 passed");
        missing(); System.out.println("P317 passed");
        water(); System.out.println("P318 passed");
        stale(); System.out.println("P319 passed");
        overlap(); System.out.println("P320 passed");
        budget(); System.out.println("P321 passed");
        materials(); System.out.println("P322 passed");
        pipeline(); System.out.println("P323 passed");
        counts(); System.out.println("P324 passed");
    }
}
