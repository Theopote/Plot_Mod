package com.plot.plugin.bridge;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.Strictness;
import com.plot.api.world.RoadSectionView;
import com.plot.plugin.bridge.BridgeProject.Design;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import java.util.function.Supplier;

import static java.nio.file.StandardOpenOption.*;

/** Design-only journal. No world permissions. Production callers can inspect, never auto-claim. */
final class BridgeOwnership {
    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();
    private static final int MAX_EVENTS = 1024;
    private static final long MAX_BYTES = 4L << 20;

    enum Action { TAKE, RELEASE }
    record Scope(String project, String file, String world, String dimension) {
        static Scope of(RoadSectionView s) {
            return new Scope(s.project(), s.file(), s.world(), s.dimension());
        }
    }
    record Claim(UUID bridge, long revision, String road, String edge, long networkRevision,
                 String projection, String digest, double from, double to) {
        Claim {
            Objects.requireNonNull(bridge);
            if (revision < 1 || networkRevision < 0 || road.isBlank() || edge.isBlank() || projection.isBlank()
                    || digest.length() != 64 || !Double.isFinite(from) || !Double.isFinite(to)
                    || from < 0 || to - from < 1) throw new IllegalArgumentException("road_source");
        }
        static Claim of(Design d) {
            var s = Objects.requireNonNull(d.source());
            return new Claim(d.id(), d.revision(), s.road(), s.edge(), s.revision(),
                s.projection(), s.digest(), s.from(), s.to());
        }
        boolean overlaps(Claim other) {
            return edge.equals(other.edge) && from < other.to && other.from < to;
        }
        boolean incompatible(Claim other) {
            return edge.equals(other.edge) && (!road.equals(other.road) || networkRevision != other.networkRevision
                || !digest.equals(other.digest) || !projection.equals(other.projection));
        }
    }
    record Event(Action action, Claim claim) {}
    record Journal(int version, Scope scope, List<Event> events) {
        Journal {
            if (version != 1 || events.size() > MAX_EVENTS) throw new IllegalArgumentException("road_source");
            events = List.copyOf(events);
            replay(events);
        }
        private static Map<UUID, Claim> replay(List<Event> events) {
            var active = new HashMap<UUID, Claim>();
            for (var e : events) {
                Claim c = Objects.requireNonNull(e.claim());
                switch (e.action()) {
                    case TAKE -> {
                        if (active.containsKey(c.bridge()) || active.values().stream().anyMatch(c::overlaps))
                            throw new IllegalArgumentException("road_competing");
                        if (active.values().stream().anyMatch(c::incompatible))
                            throw new IllegalArgumentException("road_source");
                        active.put(c.bridge(), c);
                    }
                    case RELEASE -> {
                        if (!active.remove(c.bridge(), c)) throw new IllegalArgumentException("road_source");
                    }
                }
            }
            return Map.copyOf(active);
        }
        Map<UUID, Claim> active() { return replay(events); }
        Journal append(Action action, Claim claim) {
            var next = new ArrayList<>(events);
            next.add(new Event(action, claim));
            return new Journal(version, scope, next);
        }
    }
    record Review(int active, int competing, int released, boolean stale) {}
    @FunctionalInterface interface BeforePublish { void check() throws IOException; }

    private final Path file;
    private final Path lockFile;
    private final Scope scope;
    private final BridgeSession session;

    BridgeOwnership(BridgeSession session, Path directory, RoadSectionView source) {
        if (session.temporary() || !session.matches(source.project(), source.file()))
            throw new IllegalArgumentException("road_source");
        this.session = session;
        scope = Scope.of(source);
        String key = JSON.toJson(scope);
        file = directory.resolve(UUID.nameUUIDFromBytes(key.getBytes(java.nio.charset.StandardCharsets.UTF_8)) + ".json");
        lockFile = file.resolveSibling(file.getFileName() + ".lock");
    }

    Journal read() throws IOException {
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.notExists(lockFile, LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Missing ownership journal");
            return new Journal(1, scope, List.of());
        }
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > MAX_BYTES)
            throw new IOException("Invalid ownership file");
        String raw = Files.readString(file);
        try {
            var journal = JSON.fromJson(raw, Journal.class);
            if (!scope.equals(journal.scope()) || !JSON.toJson(journal).equals(raw))
                throw new IOException("Ownership scope or schema mismatch");
            return journal;
        } catch (RuntimeException invalid) {
            throw new IOException("Invalid ownership journal", invalid);
        }
    }

    Review review(Design d) throws IOException {
        checkDesign(d);
        var key = Claim.of(d);
        var journal = read();
        int active = 0, competing = 0, released = 0;
        boolean stale = false;
        for (var c : journal.active().values()) {
            if (!key.overlaps(c) && !key.bridge().equals(c.bridge()) && !key.incompatible(c)) continue;
            if (key.equals(c)) active++;
            else {
                competing++;
                stale |= key.bridge().equals(c.bridge()) || key.incompatible(c);
            }
        }
        for (var e : journal.events())
            if (e.action() == Action.RELEASE && key.overlaps(e.claim())) released++;
        return new Review(active, competing, released, stale);
    }

    private void checkDesign(Design d) throws IOException {
        if (!scope.equals(Scope.of(d.source())) || !session.exists() || session.failure() != null
                || !session.project().bridges().contains(d)) throw new IOException("Stale bridge design");
        session.verifySource();
    }

    private void verify(Journal expected, Design d, RoadSectionView source) throws IOException {
        checkDesign(d);
        if (!expected.equals(read()) || !d.source().sameSource(source)
                || !d.source().equals(source.slice(d.source().from(), d.source().to())))
            throw new IOException("Stale ownership transaction");
    }

    // Deliberately not called by the production UI or writers until D905–D909 are accepted.
    Journal commit(Journal expected, Design d, Action action, Supplier<RoadSectionView> live,
                   BeforePublish beforePublish) throws IOException {
        var project = session.project();
        var snapshot = live.get();
        verify(expected, d, snapshot);
        var next = expected.append(action, Claim.of(d));
        Files.createDirectories(file.getParent());
        // Create the empty baseline without replacing another publisher's journal.
        // Once the lock exists, a missing journal is evidence loss, not an empty project.
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
            if (!expected.events().isEmpty() || !Files.notExists(lockFile, LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Missing ownership journal");
            Files.writeString(file, JSON.toJson(expected), CREATE_NEW, WRITE, SYNC);
        }
        try (var channel = FileChannel.open(lockFile, CREATE, WRITE, LinkOption.NOFOLLOW_LINKS);
             var lock = channel.tryLock()) {
            if (lock == null) throw new IOException("Ownership journal busy");
            verify(expected, d, snapshot);
            var staged = Files.createTempFile(file.getParent(), "ownership-", ".tmp");
            try {
                String content = JSON.toJson(next);
                Files.writeString(staged, content, WRITE, TRUNCATE_EXISTING, SYNC);
                beforePublish.check();
                if (Files.size(staged) > MAX_BYTES || !Files.readString(staged).equals(content))
                    throw new IOException("Invalid staged ownership journal");
                if (snapshot != live.get() || project != session.project())
                    throw new IOException("Road preview or bridge project replaced");
                verify(expected, d, snapshot);
                Files.move(staged, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                return next;
            } finally {
                Files.deleteIfExists(staged);
            }
        } catch (java.nio.channels.OverlappingFileLockException busy) {
            throw new IOException("Ownership journal busy", busy);
        }
    }
}
