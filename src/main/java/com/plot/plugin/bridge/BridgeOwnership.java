package com.plot.plugin.bridge;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.Strictness;
import com.plot.api.world.RoadSectionView;
import com.plot.core.command.Command;
import com.plot.core.command.CommandService;
import com.plot.plugin.bridge.BridgeProject.Design;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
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
        return read(file, lockFile, scope);
    }

    private static Journal read(Path file, Path lockFile, Scope scope) throws IOException {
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

    /** Display invalidation only. Submission still verifies under the publication lock. */
    static final class Watch {
        enum Status { CURRENT, CHANGED, INVALID }
        private final Path file, lockFile;
        private final Journal expected;
        private final Executor executor;
        private CompletableFuture<Status> pending;
        private Long next;
        private Status status = Status.CURRENT;

        Watch(BridgeOwnership store, BoundReview review, Executor executor) {
            file = store.file;
            lockFile = store.lockFile;
            expected = review.journal();
            this.executor = executor;
            if (!store.scope.equals(expected.scope())) status = Status.INVALID;
        }

        Status poll(long now) {
            if (pending != null && pending.isDone()) {
                status = pending.getNow(Status.INVALID);
                pending = null;
            }
            if (status == Status.CURRENT && pending == null && (next == null || now - next >= 0)) {
                next = now + 1_000_000_000L;
                try {
                    pending = check(file, lockFile, expected, executor);
                } catch (java.util.concurrent.RejectedExecutionException unavailable) {
                    status = Status.INVALID;
                }
            }
            return status;
        }

        private static CompletableFuture<Status> check(Path file, Path lockFile, Journal expected, Executor executor) {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    return expected.equals(read(file, lockFile, expected.scope())) ? Status.CURRENT : Status.CHANGED;
                } catch (IOException | RuntimeException invalid) {
                    return Status.INVALID;
                }
            }, executor);
        }
    }

    Review review(Design d) throws IOException {
        return bindReview(d).summary();
    }

    record BoundReview(Journal journal, Review summary) {}

    /** Pins an already reviewed claim. Never creates a claim or authorizes world writes. */
    final class Reservation {
        private final Design design;
        private final BoundReview expected;
        private final Supplier<RoadSectionView> live;
        private final RoadSectionView snapshot;
        private final BridgeProject project = session.project();

        Reservation(Design design, BoundReview expected, RoadSectionView reviewed, Supplier<RoadSectionView> live) {
            this.design = design;
            this.expected = expected;
            this.live = live;
            snapshot = Objects.requireNonNull(reviewed);
        }

        boolean current(BridgePlacementPlan.Key key) {
            return live.get() == snapshot && session.project() == project && session.failure() == null
                && key.bridge().equals(design.id()) && key.revision() == design.revision()
                && key.project().equals(session.identity().toString()) && key.world().equals(snapshot.world())
                && key.dimension().equals(snapshot.dimension()) && key.projection().equals(snapshot.projection());
        }

        // Called under the journal lock. A different session can still save the project.
        boolean persisted() {
            try {
                session.verifySource();
                return true;
            } catch (IOException | RuntimeException changed) {
                return false;
            }
        }

        FileChannel acquire(BridgePlacementPlan.Key key) throws IOException {
            if (!current(key) || !expected.summary().equals(new Review(1, 0, 0, false)))
                throw new IOException("Inactive ownership");
            var channel = FileChannel.open(lockFile, WRITE, LinkOption.NOFOLLOW_LINKS);
            try {
                if (channel.tryLock() == null) throw new IOException("Ownership journal busy");
                verify(expected.journal(), design, snapshot);
                if (!current(key) || !expected.equals(bindReview(design)))
                    throw new IOException("Ownership changed");
                return channel;
            } catch (IOException | RuntimeException error) {
                try { channel.close(); } catch (IOException close) { error.addSuppressed(close); }
                throw error;
            }
        }
    }

    BoundReview bindReview(Design d) throws IOException {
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
        return new BoundReview(journal, new Review(active, competing, released, stale));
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
        return publish(expected, d, expected.append(action, Claim.of(d)), live, beforePublish);
    }

    private Journal publish(Journal expected, Design d, Journal next, Supplier<RoadSectionView> live,
                            BeforePublish beforePublish) throws IOException {
        var project = session.project();
        var snapshot = live.get();
        verify(expected, d, snapshot);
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

    enum Change { TAKE, RELEASE, RELINK }

    /** One cursor per open ownership journal. Inverse events preserve release evidence. */
    final class History {
        private final CommandService host;
        private final long generation;
        private final Supplier<RoadSectionView> live;
        private Journal cursor;

        History(CommandService host, Supplier<RoadSectionView> live) throws IOException {
            this.host = host;
            generation = host.generation();
            this.live = live;
            cursor = read();
        }

        boolean submit(Design design, Change change, BeforePublish guard) {
            if (design.source() == null || change == null || host.generation() != generation
                    || host.isInTransaction() || !host.editsAllowed()) return false;
            var snapshot = live.get();
            if (snapshot == null || !design.source().sameSource(snapshot)) return false;
            var prior = cursor.active().get(design.id());
            var current = Claim.of(design);
            if (change == Change.TAKE ? prior != null : prior == null) return false;
            if (prior != null && (!prior.edge().equals(current.edge()) || !prior.road().equals(current.road())))
                return false;
            if (change == Change.RELINK && current.equals(prior)) return false;
            var target = change == Change.RELEASE ? null : current;
            var project = session.project();
            return host.execute(new Command() {
                private void apply(Claim from, Claim to) {
                    if (host.generation() != generation || session.project() != project || live.get() != snapshot
                            || !Objects.equals(cursor.active().get(design.id()), from))
                        throw new IllegalStateException("Stale ownership history");
                    var next = cursor;
                    if (from != null) next = next.append(Action.RELEASE, from);
                    if (to != null) next = next.append(Action.TAKE, to);
                    // Prevent a nested edit from moving the host cursor during the disk commit.
                    host.reservePlacement(this);
                    try {
                        Supplier<RoadSectionView> checkedRoad = () -> {
                            var current = live.get();
                            // Reading the road may reset the host, even on the final read before atomic move.
                            if (current != snapshot || host.generation() != generation || host.isInTransaction())
                                throw new IllegalStateException("Stale ownership history");
                            return current;
                        };
                        cursor = publish(cursor, design, next, checkedRoad, () -> {
                            guard.check();
                            checkedRoad.get();
                        });
                    } catch (IOException failure) {
                        throw new java.io.UncheckedIOException(failure);
                    } finally {
                        host.releasePlacement(this);
                    }
                }
                @Override public void execute() { apply(prior, target); }
                @Override public void undo() { apply(target, prior); }
                @Override public void redo() { apply(prior, target); }
                @Override public boolean supportsHistoryJump() { return false; }
                @Override public String getDescription() { return "Bridge ownership " + change; }
                @Override public String getDetailedDescription() { return getDescription() + " " + design.id(); }
            });
        }
    }
}
