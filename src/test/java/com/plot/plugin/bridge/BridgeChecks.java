package com.plot.plugin.bridge;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgePlacementPlan.*;
import static com.plot.plugin.bridge.BridgeProject.*;

/** Same checks run under JUnit and with a standalone JDK when Gradle is offline. */
final class BridgeChecks {
    private static final Design DRAFT = Design.draft("一号桥");
    private static final Alignment PATH = new Alignment(Space.WORLD_XZ, -2, 5, 1, 9);
    private static final Section CUSTOM = new Section(Structure.BEAM_SLAB, 3, 11.5, 1.5,
        Map.of(Role.DECK_BODY, "minecraft:stone", Role.DECK_SURFACE, "minecraft:oak_slab[type=top]"));
    private static final Design BRIDGE = DRAFT.edit("新桥", PATH, 73.5, CUSTOM);
    private static final BridgeProject PROJECT = empty().add(BRIDGE).add(DRAFT.copy("未完成"));
    private static final UUID JOB = UUID.randomUUID();
    private static final Write A = new Write(1, 2, 3, "minecraft:oak_slab[type=top]");
    private static final Write B = new Write(-1, 3, 4, "minecraft:stone");

    private static void check(boolean valid) {
        if (!valid) throw new AssertionError();
    }

    private static void invalid(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected invalid input");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage() != null);
        }
    }

    static void design() {
        check(DRAFT.validate().stream().anyMatch(d -> d.blocking));
        check(BRIDGE.validate().stream().noneMatch(d -> d.blocking));
        check(PATH.length() == 5 && new Alignment(Space.WORLD_XZ, 1, 9, -2, 5).length() == 5);
        check(BRIDGE.section().width() == 11.5 && BRIDGE.revision() == DRAFT.revision() + 1);
        check(empty().add(DRAFT).replace(BRIDGE).remove(BRIDGE.id()).equals(empty()));
        invalid(() -> PROJECT.add(BRIDGE));
        invalid(() -> PROJECT.replace(BRIDGE));
        invalid(() -> new Alignment(null, 1, 2, 3, 4));
        invalid(() -> new Alignment(Space.WORLD_XZ, 1, 2, 1, 2));
        for (double n : new double[]{Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY}) {
            invalid(() -> new Alignment(Space.WORLD_XZ, n, 0, 1, 2));
            invalid(() -> DRAFT.edit("x", PATH, n, CUSTOM));
        }
        for (double n : new double[]{-1, 0, Double.NaN, Double.POSITIVE_INFINITY}) {
            invalid(() -> new Section(CUSTOM.structure(), 1, n, 1, CUSTOM.materials()));
            invalid(() -> new Section(CUSTOM.structure(), 1, 1, n, CUSTOM.materials()));
        }
        invalid(() -> new Section(CUSTOM.structure(), 0, 1, 1, CUSTOM.materials()));
        invalid(() -> new Section(null, 1, 1, 1, CUSTOM.materials()));
        invalid(() -> new Section(CUSTOM.structure(), 1, 1, 1, Map.of()));
        invalid(() -> checkState("minecraft:oak_slab[type=top,type=bottom]"));
        invalid(() -> checkState("stone"));
        var preset = new Preset(SLAB, CUSTOM);
        invalid(() -> registry(preset, preset));
        invalid(() -> new Preset(" ", CUSTOM));
        invalid(() -> new Preset("x", null));
        Design reset = BRIDGE.applySlab();
        check(reset.id().equals(BRIDGE.id()) && reset.name().equals(BRIDGE.name()));
        check(reset.alignment().equals(PATH) && reset.elevation() == 73.5);
        check(reset.section().equals(PRESETS.get("bridge.beam.slab_v1")));
        var map = new HashMap<>(CUSTOM.materials());
        Design copy = BRIDGE.copy("副本");
        Section section = new Section(CUSTOM.structure(), 3, 11.5, 1.5, map);
        map.clear();
        check(section.equals(CUSTOM) && !copy.id().equals(BRIDGE.id()));
        check(copy.applySlab().section().width() == 7 && BRIDGE.section().width() == 11.5);
    }

    static void sessions(Path dir) throws IOException {
        var draft = new BridgeSession(dir, "id", null);
        draft.commit(PROJECT);
        check(draft.temporary() && Files.notExists(new BridgeStore(dir, "id", "A").file()));
        var damaged = new BridgeStore(dir, "id", "bad");
        Files.writeString(damaged.file(), "{");
        try {
            draft.savedAs("id", "bad");
            throw new AssertionError("Expected first save to fail");
        } catch (IOException expected) {
            check(draft.temporary() && draft.project().equals(PROJECT));
            check(Files.readString(damaged.file()).equals("{"));
        }
        var a = draft.savedAs("id", "A");
        check(!a.temporary() && a.savedAs("id", "A") == a);
        check(new BridgeSession(dir, "id", "A").project().equals(PROJECT));
        check(new BridgeSession(dir, "id", "B").project().equals(empty()));
        check(a.savedAs("other", "B").project().equals(empty()));
        var b = a.savedAs("id", "B");
        b.commit(empty());
        check(new BridgeSession(dir, "id", "B").project().equals(empty()));
        check(new BridgeSession(dir, "id", "A").project().equals(PROJECT));
        check(new BridgeSession(dir, "other", "A").project().equals(empty()));
        try {
            a.savedAs("id", "B");
            throw new AssertionError("Overwrote B");
        } catch (IOException expected) {
            check(new BridgeSession(dir, "id", "B").project().equals(empty()));
        }
    }

    static void protection(Path dir) throws IOException {
        var store = new BridgeStore(dir, "p", "C");
        store.load();
        store.save(PROJECT);
        String valid = Files.readString(store.file());
        for (String bad : List.of("{", "", "null", "{\"schemaVersion\":2,\"bridges\":[]}",
                valid.replace("WORLD_XZ", "UNKNOWN"), valid.replace("BEAM_SLAB", "ARCH"),
                valid.replace("11.5", "-1"))) {
            Files.writeString(store.file(), bad);
            try {
                store.load();
                throw new AssertionError("Accepted damaged file");
            } catch (IOException expected) {
                check(Files.readString(store.file()).equals(bad));
            }
            try {
                store.save(empty());
                throw new AssertionError("Overwrote damaged file");
            } catch (IOException expected) {
                check(Files.readString(store.file()).equals(bad));
            }
        }
        Files.writeString(store.file(), valid);
        var current = new BridgeSession(dir, "p", "C");
        Files.writeString(store.file(), "external");
        try {
            current.commit(empty());
            throw new AssertionError("Overwrote external changes");
        } catch (IOException expected) {
            check(current.project().equals(PROJECT) && Files.readString(store.file()).equals("external"));
        }
    }

    private static Key key(int change) {
        String[] parts = {"project", "world", "dimension", "session", "projection", "terrain", "materials", "algorithm", "policy"};
        if (change >= 0 && change < parts.length) parts[change] += "2";
        return new Key(parts[0], change == 9 ? UUID.randomUUID() : BRIDGE.id(), change == 10 ? 3 : 2,
            parts[1], parts[2], parts[3], parts[4], parts[5], parts[6], parts[7], parts[8]);
    }

    private static BridgePlacementPlan plan(List<Write> writes) {
        return new BridgePlacementPlan(key(-1), JOB, writes, List.of(), MaterialStatus.VERIFIED);
    }

    static void writes() {
        var list = new ArrayList<>(List.of(A, B));
        var snapshot = plan(list);
        list.clear();
        check(snapshot.writes().equals(List.of(B, A)));
        check(snapshot.writeHash().equals(plan(List.of(B, A)).writeHash()));
        Write bottom = new Write(1, 2, 3, "minecraft:oak_slab[type=bottom]");
        invalid(() -> plan(List.of(A, bottom)));
        check(!plan(List.of(A)).writeHash().equals(plan(List.of(bottom)).writeHash()));
        check(!plan(List.of(A)).writeHash().equals(plan(List.of(new Write(1, 2, 4, A.state()))).writeHash()));
    }

    static void identity() {
        var plan = plan(List.of(A));
        check(plan.isUsableFor(key(-1), JOB));
        for (int i = 0; i <= 10; i++) check(!plan.isUsableFor(key(i), JOB));
        check(!plan.isUsableFor(key(-1), UUID.randomUUID()));
        check(!plan(List.of()).isUsableFor(key(-1), JOB));
        check(!new BridgePlacementPlan(key(-1), JOB, List.of(A), DRAFT.validate()).isUsableFor(key(-1), JOB));
    }

    public static void main(String[] args) throws IOException {
        Path dir = Files.createTempDirectory("plot-bridge-");
        design();
        sessions(dir);
        protection(dir);
        writes();
        identity();
        System.out.println("5 bridge check groups passed");
    }
}
