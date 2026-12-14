package com.plot.plugin.bridge;

import com.plot.core.context.ApplicationContext;
import com.plot.core.context.PluginContext;
import com.plot.plugin.bridge.BridgeProject.*;
import java.nio.file.Files;
import java.util.*;
import static com.plot.plugin.bridge.BridgeProject.*;
import static com.plot.plugin.bridge.SlabChecks.*;

final class GeometryChecks {
    private static final double[][] CASES = {{1,-2,10.5,19,0,-3},{1,-2.5,-3,10,-4,10},{-1,-.75,.5,-2.75,-5,-3},{.5,-1.25,6,-23.25,3,-25}};
    private static final SlabPlanner.Site SITE = new SlabPlanner.Site() {
        public String verifyMaterial(String state) { return state; }
        public void checkColumn(int x, int z, int bottom, int top) {}
    };
    private record Cell(int x, int z) {}
    private static Design design(Section s, double... v) {
        return BASE.edit("grid", new Alignment(Space.WORLD_XZ,v[0],v[1],v[2],v[3]),64,s);
    }
    private static BridgePlacementPlan make(Design d) {
        return BridgePlanner.plan(d,key(d),JOB,SITE);
    }
    private static Set<Cell> layer(BridgePlacementPlan p, int y) {
        Set<Cell> cells = new HashSet<>();
        for (var w : p.writes()) if (w.y()==y) check(cells.add(new Cell(w.x(),w.z())));
        return cells;
    }
    private static int parts(Set<Cell> layer) {
        var left = new HashSet<>(layer);
        var work = new ArrayDeque<Cell>();
        int count = 0;
        while (!left.isEmpty()) {
            count++;
            work.add(left.iterator().next());
            while (!work.isEmpty()) {
                Cell c = work.remove();
                if (!left.remove(c)) continue;
                work.add(new Cell(c.x+1,c.z));
                work.add(new Cell(c.x-1,c.z));
                work.add(new Cell(c.x,c.z+1));
                work.add(new Cell(c.x,c.z-1));
            }
        }
        return count;
    }
    static void endpoints() {
        for (int i=0;i<CASES.length;i++) {
            var v = CASES[i];
            var p = make(design(PRESETS.get(i==2 ? TWIN : BOX),v));
            check(p.writes().stream().noneMatch(w -> w.x()==v[4] && w.z()==v[5]));
            verify(p,i==2);
        }
    }
    static void subset() {
        for (var v : CASES) for (var id : List.of(BOX,TWIN)) {
            var p = make(design(PRESETS.get(id),v));
            var deck = layer(p,62);
            for (var w : p.writes()) check(deck.contains(new Cell(w.x(),w.z())));
        }
    }
    private static void verify(BridgePlacementPlan p, boolean twin) {
        var deck = layer(p,62);
        var top = layer(p,61);
        var web = layer(p,60);
        check(deck.equals(layer(p,63)) && deck.containsAll(top) && top.containsAll(web));
        check(top.equals(layer(p,58)) && web.equals(layer(p,59)));
        check(parts(deck)==1 && parts(top)==(twin ? 2 : 1) && parts(web)==2);
        check(top.size()>web.size());
        check(p.writes().size()==2*(deck.size()+top.size()+web.size()));
    }

    // Independent Sutherland-Hodgman oracle. Clip the cell in unnormalised path coordinates.
    private record P(double s, double u) {}
    private static List<P> clip(List<P> in, boolean along, double limit, int direction) {
        if (in.isEmpty()) return in;
        List<P> out = new ArrayList<>();
        P prev = in.getLast();
        for (P next : in) {
            double a = direction*((along ? prev.s : prev.u)-limit);
            double b = direction*((along ? next.s : next.u)-limit);
            if ((a<0)!=(b<0)) {
                double t = a/(a-b);
                out.add(along ? new P(limit,prev.u+t*(next.u-prev.u))
                    : new P(prev.s+t*(next.s-prev.s),limit));
            }
            if (b>=0) out.add(next);
            prev = next;
        }
        return out;
    }
    private static boolean overlaps(Alignment a, int x, int z, double lo, double hi) {
        double dx = a.x2()-a.x1(), dz = a.z2()-a.z1();
        double length = Math.hypot(dx,dz);
        List<P> polygon = new ArrayList<>();
        for (int i=0;i<4;i++) {
            double u = x-a.x1()+(i==1||i==2 ? 1 : 0), v = z-a.z1()+(i>=2 ? 1 : 0);
            polygon.add(new P(u*dx+v*dz,v*dx-u*dz));
        }
        polygon = clip(clip(polygon,true,0,1),true,dx*dx+dz*dz,-1);
        polygon = clip(clip(polygon,false,lo*length,1),false,hi*length,-1);
        for (int i=2;i<polygon.size();i++) {
            P o = polygon.getFirst(), b = polygon.get(i-1), c = polygon.get(i);
            if ((b.s-o.s)*(c.u-o.u)!=(b.u-o.u)*(c.s-o.s)) return true;
        }
        return false;
    }
    private static void oracle(Design d, BridgePlacementPlan plan) {
        var a = d.alignment();
        var s = d.section();
        double w = s.width()/2;
        var deck = layer(plan,62);
        var top = layer(plan,61);
        var web = layer(plan,60);
        for (int x=(int)Math.floor(Math.min(a.x1(),a.x2())-w);x<Math.max(a.x1(),a.x2())+w;x++)
            for (int z=(int)Math.floor(Math.min(a.z1(),a.z2())-w);z<Math.max(a.z1(),a.z2())+w;z++) {
                var c = new Cell(x,z);
                check(deck.contains(c)==overlaps(a,x,z,-w,w));
                if (s.box()!=null) {
                    double r = s.box().width()/2.0;
                    check(top.contains(c)==overlaps(a,x,z,-r,r));
                    check(web.contains(c)==(overlaps(a,x,z,-r,1-r)||overlaps(a,x,z,r-1,r)));
                } else {
                    double mid = s.twin().spacing()/2.0;
                    double f = s.twin().flange()/2.0, h = s.twin().web()/2.0;
                    check(top.contains(c)==(overlaps(a,x,z,mid-f,mid+f)||overlaps(a,x,z,-mid-f,-mid+f)));
                    check(web.contains(c)==(overlaps(a,x,z,mid-h,mid+h)||overlaps(a,x,z,-mid-h,-mid+h)));
                }
            }
    }
    static void randomSections() {
        var r = new Random(1223);
        for (int i=0;i<256;i++) {
            boolean twin = r.nextBoolean();
            int parity = r.nextInt(2);
            var s = new Section(twin ? Structure.BEAM_TWIN_GIRDER : Structure.BEAM_BOX,1,
                11+r.nextInt(4),2,PRESETS.get(BOX).materials(),
                twin ? null : new Box(6+parity,4,true,1),
                twin ? new Twin(6+parity,1+parity,3+parity,4) : null);
            double x = r.nextInt(-60,61)/4.0, z = r.nextInt(-60,61)/4.0;
            double dx = i%8==0 ? 0 : i%8==1 ? .25 : r.nextInt(1,85)/4.0;
            double dz = i%8==2 ? 0 : (r.nextBoolean()?1:-1)*(i%8==1 ? .25 : r.nextInt(1,85)/4.0);
            var d = design(s,x,z,x+dx,z+dz);
            try {
                var p = make(d);
                verify(p,twin);
                var reverse = make(design(s,x+dx,z+dz,x,z));
                check(p.writes().equals(reverse.writes()) && p.writeHash().equals(reverse.writeHash()));
                if (dx!=0 && dz!=0) oracle(d,p);
                translate(d,p);
            } catch (RuntimeException | AssertionError e) {
                throw new AssertionError("seed=1223 sample="+i+" "+d,e);
            }
        }
    }
    private static void translate(Design d, BridgePlacementPlan p) {
        var a = d.alignment();
        int x = 29_000_000, z = -29_000_000;
        var q = make(design(d.section(),a.x1()+x,a.z1()+z,a.x2()+x,a.z2()+z));
        check(p.writes().size()==q.writes().size());
        for (int i=0;i<p.writes().size();i++) {
            var w = p.writes().get(i);
            var v = q.writes().get(i);
            check(w.x()+x==v.x() && w.z()+z==v.z() && w.y()==v.y() && w.state().equals(v.state()));
        }
    }
    static void large() {
        for (String id : List.of(BOX,TWIN)) {
            var d = design(PRESETS.get(id),0,.25,135,.25+1.0/1024);
            translate(d,make(d));
        }
        var near = design(PRESETS.get(BOX),0,0,204,0);
        check(make(near).writes().size()==8160);
    }
    static void continuity() {
        for (String id : List.of(BOX,TWIN)) for (var v : CASES)
            verify(make(design(PRESETS.get(id),v)),id.equals(TWIN));
    }
    static void slabBaseline() {
        GirderChecks.slab();
        for (int i=0;i<4;i++) {
            var p = make(design(PRESETS.get(SLAB),CASES[i]));
            System.out.println("slab "+i+" "+p.writes().size());
            check(p.writes().size()==new int[]{404,236,60,392}[i]);
        }
    }
    private static BridgePanel panel(Design d) throws Exception {
        var s = new BridgeSession(Files.createTempDirectory("section"),"test",null);
        s.commit(BridgeProject.empty().add(d));
        return new BridgePanel(s,PluginContext.from(ApplicationContext.getInstance()));
    }
    static void keep() throws Exception {
        var d = SlabChecks.design(0,0,10,0,15,3);
        var ui = panel(d);
        for (String id : List.of(BOX,TWIN,SLAB)) {
            ui.choose(PRESETS.get(id),false);
            var n = ui.edited();
            check(n.id().equals(d.id()) && n.name().equals(d.name()) && n.alignment().equals(d.alignment())
                && n.elevation()==d.elevation() && n.section().width()==15 && n.section().thickness()==3);
            check(n.section().materials().get(Role.DECK_BODY).equals(BODY));
        }
        ui = panel(design(PRESETS.get(SLAB),CASES[0]));
        ui.choose(PRESETS.get(BOX),false);
        reject("box_width",ui::edited);
    }
    static void reset() throws Exception {
        var d = SlabChecks.design(0,0,10,0,15,3);
        var ui = panel(d);
        ui.choose(PRESETS.get(TWIN),true);
        check(ui.edited().equals(d.applyPreset(TWIN)) && ui.hasPendingEdits());
    }
    static void counts() {
        for (String id : List.of(SLAB,BOX,TWIN)) {
            var d = design(PRESETS.get(id),CASES[0]);
            var p = make(d);
            int n = BridgeRuntime.countGirders(p,d);
            check(n==p.writes().stream().filter(w -> w.state().equals("minecraft:gray_concrete")).count());
            check(p.writes().size()-n==2*layer(p,63).size());
        }
    }
    public static void main(String[] args) throws Exception {
        endpoints(); System.out.println("G221 passed");
        subset(); System.out.println("G222 passed");
        randomSections(); System.out.println("G223 passed");
        large(); System.out.println("G224 passed");
        continuity(); System.out.println("G225 passed");
        slabBaseline(); System.out.println("G226 passed");
        keep(); System.out.println("G227 passed");
        reset(); System.out.println("G228 passed");
        counts(); System.out.println("G229 passed");
    }
}
