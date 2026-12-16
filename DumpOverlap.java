import com.plot.plugin.bridge.*;
import static com.plot.plugin.bridge.BridgeProject.*;
public class DumpOverlap {
  public static void main(String[] a) {
    var s = PRESETS.get(SLAB);
    var d = BASE.edit("ap", new Alignment(Space.WORLD_XZ, 0, 0, 40, 0), 64, s);
    Section sec = d.section();
    var ap = new ApproachSpec(ApproachPlacement.START, 8, ApproachWidthMode.INHERIT_DECK, null, ApproachTargetMode.MANUAL, 64.0);
    d = d.edit(d.name(), d.alignment(), d.elevation(), new Section(sec.structure(), sec.spanCount(), sec.width(), sec.thickness(), sec.materials(), sec.box(), sec.twin(), sec.support(), sec.abutment(), ap));
    var deck = BridgeApproachAnalysis.deckColumns(d);
    var foot = BridgeApproach.prepare(d);
    int o = 0;
    for (var c : foot.start()) if (deck.contains(c)) o++;
    System.out.println("deck="+deck.size()+" start="+foot.start().size()+" overlap="+o);
    var d2 = BASE.edit("ap", new Alignment(Space.WORLD_XZ, 0, 0, 30, 40), 64, s);
    sec = d2.section();
    d2 = d2.edit(d2.name(), d2.alignment(), d2.elevation(), new Section(sec.structure(), sec.spanCount(), sec.width(), sec.thickness(), sec.materials(), sec.box(), sec.twin(), sec.support(), sec.abutment(), ap));
    deck = BridgeApproachAnalysis.deckColumns(d2);
    foot = BridgeApproach.prepare(d2);
    o = 0;
    for (var c : foot.start()) if (deck.contains(c)) o++;
    System.out.println("diag deck="+deck.size()+" start="+foot.start().size()+" overlap="+o);
  }
}
