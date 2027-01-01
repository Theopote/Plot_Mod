package com.plot.plugin.bridge;

import com.plot.api.world.IBlockPlacementService;
import com.plot.api.world.IBlockPlacementService.*;
import com.plot.core.command.Command;
import com.plot.core.command.CommandService;
import com.plot.plugin.bridge.BridgePlacementPlan.Key;
import net.minecraft.util.math.BlockPos;
import java.util.*;
import java.util.function.Consumer;

/** One confirmed snapshot. Undo and redo operate exclusively on observed, successful positions. */
final class BridgeBuild implements CommandService.AsyncReplay {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(BridgeBuild.class);
    private final Set<BlockPos> uncertainReplay = new HashSet<>();
    private String operation = "construction";
    private BridgeRecovery journal;
    private BridgeRecovery.Entry pending;
    private String planHash;
    private boolean journalFailed;
    boolean journalFailed() { return journalFailed; }
    BridgeBuild withJournal(BridgeRecovery journal) {
        this.journal = journal;
        return this;
    }
    private boolean orphaned;
    private CommandService owner;
    private long generation;

    String operation() { return operation; }
    boolean ownedHere() { return current() && access.owns(key); }
    boolean orphaned() { return orphaned; }
    void detach() { cancel(); }

    private boolean current() {
        return owner == null || generation == owner.generation();
    }

    void startOwned(BridgePlacementPlan plan, UUID token, CommandService history) {
        if (total != 0) throw new IllegalStateException("expired");
        // Freeze before History reserve — refused cut plans must not occupy ownership.
        assertConstructionEligible(plan, token);
        history.reservePlacement(this);
        owner = history;
        generation = history.generation();
        try {
            startUnchecked(plan, token, ignored -> {
                orphaned = !ownedHere() || !history.recordIndependent(this, generation);
                if (orphaned) {
                    for (int i = 0; i < applied.size(); i++)
                        audit("DETACHED", applied.get(i), originals.get(i).blockId());
                }
            });
        } catch (RuntimeException error) {
            history.releasePlacement(this);
            throw error;
        }
    }

    /** Production start — refuses ineligible plans before any History/world work. */
    void start(BridgePlacementPlan plan, UUID token, Consumer<Command> history) {
        assertConstructionEligible(plan, token);
        startUnchecked(plan, token, history);
    }

    private void assertConstructionEligible(BridgePlacementPlan plan, UUID token) {
        if (!plan.isEligibleForConstruction(key, token)) {
            if (plan.hasFormalCuts())
                throw new IllegalArgumentException("excavation_build_not_available");
            throw new IllegalStateException("expired");
        }
    }

    private void audit(String status, BlockWrite write, String before) {
        LOG.warn("Bridge recovery {} {} {} position={} before={} target={}",
            status, operation, key, write.pos(), before, write.blockId());
    }

    interface Access {
        boolean valid(Key key, boolean building);
        default boolean owns(Key key) { return valid(key, false); }
        String before(BlockPos pos);
        default boolean safeToPlace(BlockPos pos) { return true; }
        /** Optional redo preflight for remaining writes (including upper-only). */
        default void admitRedo(List<BlockWrite> remaining) {}
        /** Optional stage gate before a dependency wave (caps / upper). */
        default boolean stageReady(List<BlockWrite> upcomingWave) { return true; }
        /** Full-plan settle: ground + shafts + caps. */
        default boolean structureIntact() { return true; }
        /**
         * Partial-history settle scoped to historical / remaining targets.
         * Default falls back to full {@link #structureIntact()}.
         */
        default boolean structureIntactFor(List<BlockWrite> scope) { return structureIntact(); }
        boolean observed(BlockPos pos, String state);
    }

    private final IBlockPlacementService scheduler;
    private final Access access;
    private final Key key;
    private final String title;
    private final Date timestamp = new Date();
    private List<BlockWrite> applied = List.of();
    private List<BlockWrite> originals = List.of();
    /** Retained plan writes for redo/undo wave filtering. */
    private List<BlockWrite> planFull = List.of();
    private List<List<Integer>> planWaves = List.of();
    private final Map<BlockPos, Integer> planIndexByPos = new HashMap<>();
    private BridgeWriteLedger ledger;
    private final Map<BlockPos, String> railSupports = new HashMap<>();
    private long submission;
    private boolean stop;
    private boolean running;
    private int total;
    private int progressed;
    private int aggSuccess;
    private int aggFailed;
    private int aggUnchanged;
    private ExecutionResult result;
    private boolean settled;

    BridgeBuild(IBlockPlacementService scheduler, Access access, Key key, String title) {
        this.scheduler = scheduler;
        this.access = access;
        this.key = key;
        this.title = title;
    }

    static List<BlockWrite> writes(BridgePlacementPlan plan) {
        return plan.writes().stream().map(w ->
            new BlockWrite(new BlockPos(w.x(), w.y(), w.z()), w.state())).toList();
    }

    /** Preserve logical wave coverage, but require a scheduler acknowledgement between cut levels. */
    static List<List<Integer>> executionWaves(BridgePlacementPlan plan) {
        var waves = BridgeSupports.waves(plan);
        if (!plan.hasFormalCuts()) return waves;
        var split = new ArrayList<List<Integer>>();
        var approach = plan.terrain().approach();
        for (var wave : waves) {
            if (wave.isEmpty() || !approach.isCut(plan.writes().get(wave.getFirst()))) {
                split.add(wave);
                continue;
            }
            var levels = new TreeMap<Integer, List<Integer>>(Comparator.reverseOrder());
            for (int index : wave) {
                var w = plan.writes().get(index);
                if (!approach.isCut(w)) throw new IllegalStateException("wave_cover");
                levels.computeIfAbsent(w.y(), y -> new ArrayList<>()).add(index);
            }
            split.addAll(levels.values());
        }
        return List.copyOf(split);
    }

    private boolean evidenceIntact() {
        if (ledger == null) return true;
        try {
            return ownedHere() && ledger.matches(access);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private void resetProgress(int operationTotal) {
        total = operationTotal;
        progressed = 0;
        aggSuccess = 0;
        aggFailed = 0;
        aggUnchanged = 0;
        settled = false;
        stop = false;
    }

    private void startUnchecked(BridgePlacementPlan plan, UUID token, Consumer<Command> history) {
        if (!plan.isUsableForPreview(key, token) || total != 0) throw new IllegalStateException("expired");
        planHash = plan.writeHash();
        List<BlockWrite> full = writes(plan);
        planFull = List.copyOf(full);
        planWaves = executionWaves(plan);
        if (plan.hasFormalCuts()) ledger = new BridgeWriteLedger(plan, full, access);
        planIndexByPos.clear();
        for (int i = 0; i < full.size(); i++) planIndexByPos.put(full.get(i).pos(), i);
        for (var entry : plan.roles().entrySet()) {
            boolean light = entry.getValue() == BridgeProject.Role.LIGHT;
            if (!light && entry.getValue() != BridgeProject.Role.RAILING && entry.getValue() != BridgeProject.Role.TRACK) continue;
            var w = entry.getKey();
            var pos = new BlockPos(w.x(), w.y(), w.z());
            Integer support = planIndexByPos.get(pos.down());
            BridgeProject.Role supportRole = support == null ? null : plan.roles().get(plan.writes().get(support));
            boolean supported = light
                ? supportRole == BridgeProject.Role.RAILING || supportRole == BridgeProject.Role.COVER_POST
                    || supportRole == BridgeProject.Role.TOWER || supportRole == BridgeProject.Role.ARCH_RING
                : supportRole == BridgeProject.Role.DECK_SURFACE;
            if (!supported)
                throw new IllegalStateException("railing_edge");
            if (!"minecraft:air".equals(access.before(pos)))
                throw new BridgeSupports.Problem("clearance", new BridgeSupports.Cell(w.x(), w.z()));
            railSupports.put(pos, full.get(support).blockId());
        }
        operation = "construction";
        reserve(full, full);
        resetProgress(full.size());
        List<BlockWrite> after = new ArrayList<>();
        List<BlockWrite> before = new ArrayList<>();
        boolean[] planSuccess = new boolean[full.size()];
        String[] planBaselines = new String[full.size()];
        int[] counts = new int[2];
        runWave(0, planWaves, full, null, true, planSuccess, planBaselines, counts, after, before,
            () -> finishConstruction(full, planSuccess, planBaselines, counts, after, before, history, false),
            cancelled -> finishConstruction(full, planSuccess, planBaselines, counts, after, before, history, cancelled));
    }

    /**
     * Shared dependency-wave runner for construction and replay.
     * @param expectedByPlanIndex null for construction; otherwise parallel expected baselines by plan index
     * @param gateStages whether to call stageReady (false for undo)
     */
    private void runWave(int waveIndex, List<List<Integer>> waves, List<BlockWrite> full,
                         String[] expectedByPlanIndex, boolean gateStages,
                         boolean[] planSuccess, String[] planBaselines, int[] counts,
                         List<BlockWrite> after, List<BlockWrite> before,
                         Runnable onComplete, Consumer<Boolean> onAbort) {
        if (stop || !current()) {
            onAbort.accept(true);
            return;
        }
        if (waveIndex >= waves.size()) {
            onComplete.run();
            return;
        }
        List<Integer> planIdx = waves.get(waveIndex);
        if (planIdx.isEmpty()) {
            runWave(waveIndex + 1, waves, full, expectedByPlanIndex, gateStages,
                planSuccess, planBaselines, counts, after, before, onComplete, onAbort);
            return;
        }
        List<BlockWrite> wave = planIdx.stream().map(full::get).toList();
        List<BlockWrite> expected = null;
        if (expectedByPlanIndex != null) {
            expected = new ArrayList<>(wave.size());
            for (int pi : planIdx) expected.add(new BlockWrite(full.get(pi).pos(), expectedByPlanIndex[pi]));
        }
        if (!evidenceIntact() || (gateStages && !access.stageReady(wave))) {
            stop = true;
            onAbort.accept(true);
            return;
        }
        try {
            submit(wave, expected, done -> {
                counts[0] += done.failed();
                counts[1] += done.unchanged();
                aggFailed += done.failed();
                aggUnchanged += done.unchanged();
                aggSuccess += done.success();
                List<String> captured = done.capturedBaselinesAtWriteTime();
                for (int local : done.successfulWriteIndices()) {
                    int pi = planIdx.get(local);
                    planSuccess[pi] = true;
                    planBaselines[pi] = local < captured.size() ? captured.get(local) : "";
                    if (expectedByPlanIndex == null) {
                        after.add(full.get(pi));
                        before.add(new BlockWrite(full.get(pi).pos(), planBaselines[pi]));
                    }
                    uncertainReplay.remove(wave.get(local).pos());
                }
                for (int local : done.unconfirmedIndices()) {
                    int pi = planIdx.get(local);
                    if (local < captured.size()) planBaselines[pi] = captured.get(local);
                    uncertainReplay.add(wave.get(local).pos());
                    audit("UNCONFIRMED", wave.get(local),
                        local < captured.size() ? captured.get(local) : "");
                }
                progressed += done.sent() + done.unchanged();
                if (ledger != null && (!ledger.acknowledge(wave, done) || !evidenceIntact())) stop = true;
                boolean waveOk = done.isFullSuccess() && done.unconfirmedIndices().isEmpty() && !stop;
                if (!waveOk) {
                    onAbort.accept(done.cancelled() || stop);
                    return;
                }
                try {
                    runWave(waveIndex + 1, waves, full, expectedByPlanIndex, gateStages,
                        planSuccess, planBaselines, counts, after, before, onComplete, onAbort);
                } catch (RuntimeException error) {
                    LOG.error("Bridge wave submit failed for {}", key, error);
                    stop = true;
                    onAbort.accept(true);
                }
            });
        } catch (RuntimeException error) {
            LOG.error("Bridge wave submit failed for {}", key, error);
            running = false;
            stop = true;
            onAbort.accept(true);
        }
    }

    private void finishConstruction(List<BlockWrite> full, boolean[] planSuccess, String[] planBaselines,
                                    int[] counts, List<BlockWrite> after, List<BlockWrite> before,
                                    Consumer<Command> history, boolean cancelled) {
        if (settled) return;
        settled = true;
        // Structure conflict is a task abort — do not invent placement failures.
        if (!cancelled && !after.isEmpty() && !access.structureIntact()) cancelled = true;
        applied = List.copyOf(after);
        originals = List.copyOf(before);
        List<Integer> successIdx = new ArrayList<>();
        List<String> baselines = new ArrayList<>(Collections.nCopies(full.size(), ""));
        List<Integer> unconfirmed = new ArrayList<>();
        for (int i = 0; i < full.size(); i++) {
            if (planBaselines[i] != null) baselines.set(i, planBaselines[i]);
            if (planSuccess[i]) successIdx.add(i);
            else if (uncertainReplay.contains(full.get(i).pos())) unconfirmed.add(i);
        }
        result = new ExecutionResult(successIdx.size(), counts[0], full.size(), cancelled,
            List.copyOf(successIdx), List.copyOf(baselines), counts[1], List.copyOf(unconfirmed));
        running = false;
        persist(full);
        try {
            if (!after.isEmpty()) history.accept(this);
        } finally {
            if (owner != null) owner.releasePlacement(this);
        }
    }

    private void reserve(List<BlockWrite> scope, List<BlockWrite> request) {
        if (journal == null) return;
        if (pending != null || journalFailed) throw new IllegalStateException("journal_error");
        pending = journal.prepare(key, planHash, operation, scope, request);
    }

    private void persist(List<BlockWrite> writes) {
        if (journal == null) return;
        try {
            // Keep the pre-dispatch reservation until the final evidence is durable.
            journal.save(key, planHash, operation, writes, result, !ownedHere());
            journal.release(pending);
            pending = null;
        } catch (java.io.IOException | RuntimeException error) {
            journalFailed = true;
            LOG.error("Cannot persist bridge recovery for {}", key, error);
        }
    }

    /**
     * Planned write vs live world block. Walls/fences/panes rewrite connection props after
     * neighbor updates; those must not poison undo/redo evidence the way a real edit would.
     */
    private static boolean sameBlockEvidence(String planned, String current) {
        return BridgeSite.detailStateMatches(current, planned);
    }

    private void submit(List<BlockWrite> request, List<BlockWrite> expected,
                        Consumer<ExecutionResult> complete) {
        boolean building = expected == null;
        if (running || scheduler.isBusy() || !scheduler.supportsCheckedWrites()) throw new IllegalStateException("busy");
        if (stop || !current() || !access.valid(key, building) || request.isEmpty()) throw new IllegalStateException("expired");
        var allowed = Set.copyOf(request);
        if (allowed.size() != request.size()) throw new IllegalStateException("changed");
        Map<BlockPos, String> match = new HashMap<>();
        if (!building) {
            for (BlockWrite w : expected) {
                if (!sameBlockEvidence(w.blockId(), access.before(w.pos()))) throw new IllegalStateException("changed");
                match.put(w.pos(), w.blockId());
            }
        }
        if (stop || !current()) throw new IllegalStateException("expired");
        running = true;
        if (total == 0) total = request.size();
        long ticket = ++submission;
        try {
            scheduler.enqueueChecked(request, new WriteGuard() {
                private final Map<BlockPos, String> batch = new HashMap<>();
                private boolean checkedBatch;

                public boolean beforeBatch(List<BlockWrite> upcoming) {
                    checkedBatch = true;
                    batch.clear();
                    if (cancelled()) return false;
                    for (var write : upcoming) {
                        if (!allowed.contains(write)) return false;
                        String state = access.before(write.pos());
                        if (stop || !current() || state == null
                                || (!building && !sameBlockEvidence(match.get(write.pos()), state))
                                || batch.put(write.pos(), state) != null) return false;
                    }
                    return !cancelled();
                }

                public boolean cancelled() {
                    if (ticket != submission) return true;
                    if (!stop && (!current() || !access.valid(key, building))) stop = true;
                    return stop;
                }
                public String baseline(BlockWrite write) {
                    if (cancelled()) return null;
                    if (!allowed.contains(write)) {
                        stop = true;
                        return null;
                    }
                    if ((building || "redo_action".equals(operation)) && !access.safeToPlace(write.pos())) {
                        stop = true;
                        return null;
                    }
                    // A newly attached rail must never be broken by restoring its supporting deck.
                    if ("undo_action".equals(operation) && railSupports.containsKey(write.pos().up())
                            && !"minecraft:air".equals(access.before(write.pos().up()))) {
                        stop = true;
                        return null;
                    }
                    String value = access.before(write.pos());
                    // Sibling wall/fence/pane undos rewrite connection props on remaining batch
                    // members; treat that as the same evidence, not an external edit.
                    if (checkedBatch && (value == null
                            || !sameBlockEvidence(batch.remove(write.pos()), value))) {
                        stop = true;
                        return null;
                    }
                    if (!"undo_action".equals(operation) && railSupports.containsKey(write.pos())) {
                        if (!"minecraft:air".equals(value)
                            || !sameBlockEvidence(railSupports.get(write.pos()), access.before(write.pos().down()))) {
                            stop = true;
                            return null;
                        }
                    }
                    if (ledger != null && !ledger.dispatch(write, value, access)) {
                        stop = true;
                        return null;
                    }
                    // Reading terrain or the baseline can invalidate the session before dispatch.
                    if (cancelled()) return null;
                    return building || sameBlockEvidence(value, match.get(write.pos())) ? value : null;
                }
                public boolean observed(BlockWrite write) {
                    return ticket == submission && access.observed(write.pos(), write.blockId());
                }
            }, done -> {
                if (ticket != submission) return;
                submission++;
                result = done;
                running = false;
                try {
                    var captured = done.capturedBaselinesAtWriteTime();
                    for (int i : done.unconfirmedIndices()) {
                        if (i < 0 || i >= request.size()) continue;
                        var write = request.get(i);
                        String base = i < captured.size() ? captured.get(i) : "";
                        if (!building) {
                            uncertainReplay.add(write.pos());
                            audit("UNCONFIRMED", write, base);
                        }
                    }
                    if (!building && (!current() || !access.owns(key))) {
                        for (int i : done.successfulWriteIndices()) {
                            if (i < 0 || i >= request.size()) continue;
                            String base = i < captured.size() ? captured.get(i) : "";
                            audit("DETACHED", request.get(i), base);
                        }
                    }
                } finally {
                    complete.accept(done);
                }
            });
        } catch (RuntimeException error) {
            // A rejected enqueue may still retain its guard and completion callback.
            if (ticket == submission) submission++;
            running = false;
            throw error;
        }
    }

    @Override public void replay(boolean undo, Consumer<Boolean> settledCallback) {
        List<BlockWrite> target = undo ? originals : applied;
        List<BlockWrite> source = undo ? applied : originals;
        if (running || !current() || !access.valid(key, false)) throw new IllegalStateException("expired");
        if (journalFailed || pending != null) throw new IllegalStateException("journal_error");
        if (!evidenceIntact()) throw new IllegalStateException("terrain_changed");
        Map<BlockPos, BlockWrite> want = new LinkedHashMap<>();
        Map<BlockPos, String> expect = new HashMap<>();
        for (int i = 0; i < target.size(); i++) {
            BlockWrite write = target.get(i);
            if (sameBlockEvidence(write.blockId(), access.before(write.pos()))) continue;
            if (uncertainReplay.contains(write.pos())) throw new IllegalStateException("unconfirmed");
            want.put(write.pos(), write);
            expect.put(write.pos(), source.get(i).blockId());
        }
        operation = undo ? "undo_action" : "redo_action";
        if (want.isEmpty()) {
            resetProgress(Math.max(target.size(), 0));
            boolean cancelled = !replayTargetsIntact(undo);
            result = new ExecutionResult(0, 0, 0, cancelled, List.of(), List.of(), 0, List.of());
            boolean ok = !cancelled && ownedHere();
            if (ok) uncertainReplay.clear();
            settledCallback.accept(ok);
            return;
        }
        if (!undo) access.admitRedo(List.copyOf(want.values()));

        if (planWaves.isEmpty() || planFull.isEmpty()) throw new IllegalStateException("wave_cover");
        List<List<Integer>> baseWaves = planWaves;
        List<BlockWrite> full = planFull;
        String[] expectedByPlan = new String[full.size()];
        boolean[] planSuccess = new boolean[full.size()];
        String[] planBaselines = new String[full.size()];
        Set<Integer> need = new HashSet<>();
        for (var e : want.entrySet()) {
            Integer pi = planIndexByPos.get(e.getKey());
            if (pi == null) throw new IllegalStateException("wave_cover");
            need.add(pi);
            // For redo: write applied target; expected current is original baseline.
            // For undo: write original baseline; expected current is applied target.
            expectedByPlan[pi] = expect.get(e.getKey());
        }

        List<List<Integer>> filtered = new ArrayList<>();
        List<List<Integer>> ordered = undo ? new ArrayList<>(baseWaves) : baseWaves;
        if (undo) Collections.reverse(ordered);
        for (List<Integer> wave : ordered) {
            var part = new ArrayList<Integer>();
            for (int pi : wave) if (need.contains(pi)) part.add(pi);
            if (undo && !part.isEmpty()) {
                boolean cutWave = part.stream().anyMatch(pi -> {
                    String id = full.get(pi).blockId();
                    return id != null && (id.equals("minecraft:air") || id.equals("air")
                        || id.startsWith("minecraft:cave_air") || id.startsWith("minecraft:void_air"));
                });
                // Cut AIR undos restore solids low→high. Clearing placed solids must go high→low
                // so gravity decks (gravel/sand ballast) are removed before their supports.
                if (cutWave) Collections.reverse(part);
                else part.sort((a, b) -> Integer.compare(
                    full.get(b).pos().getY(), full.get(a).pos().getY()));
            }
            if (!part.isEmpty()) filtered.add(part);
        }
        Set<Integer> covered = new HashSet<>();
        for (var part : filtered) for (int pi : part)
            if (!covered.add(pi)) throw new IllegalStateException("wave_cover");
        if (!covered.equals(need)) throw new IllegalStateException("wave_cover");
        // Operation targets in plan-index space: redo = applied; undo = originals (air/solids/water).
        List<BlockWrite> replayFull = new ArrayList<>(full);
        for (int pi : need) replayFull.set(pi, want.get(full.get(pi).pos()));

        int[] counts = new int[2];
        List<BlockWrite> after = new ArrayList<>();
        List<BlockWrite> before = new ArrayList<>();
        Set<Integer> needCopy = Set.copyOf(need);
        reserve(target, List.copyOf(want.values()));
        resetProgress(want.size());
        runWave(0, filtered, replayFull, expectedByPlan, !undo, planSuccess, planBaselines, counts,
            after, before,
            () -> finishReplay(want.size(), counts, replayFull, planSuccess, planBaselines, needCopy,
                settledCallback, false),
            cancelled -> finishReplay(want.size(), counts, replayFull, planSuccess, planBaselines, needCopy,
                settledCallback, cancelled));
    }

    // Include positions skipped at admission and earlier waves that may have changed since acknowledgement.
    private boolean replayTargetsIntact(boolean undo) {
        try {
            if (!ownedHere() || (!undo && !access.structureIntactFor(applied))) return false;
            for (var write : undo ? originals : applied)
                if (!sameBlockEvidence(write.blockId(), access.before(write.pos()))) return false;
            return ownedHere();
        } catch (RuntimeException unavailable) {
            LOG.warn("Cannot verify bridge replay targets for {}", key, unavailable);
            return false;
        }
    }

    private void finishReplay(int operationTotal, int[] counts, List<BlockWrite> replayFull,
                              boolean[] planSuccess, String[] planBaselines, Set<Integer> need,
                              Consumer<Boolean> settledCallback, boolean cancelled) {
        if (settled) return;
        settled = true;
        if (!cancelled && counts[0] == 0 && !replayTargetsIntact("undo_action".equals(operation)))
            cancelled = true;
        // Compact op index space: only this operation's need targets, stable plan order.
        List<Integer> orderedNeed = new ArrayList<>(need);
        Collections.sort(orderedNeed);
        List<BlockWrite> opWrites = new ArrayList<>(orderedNeed.size());
        List<String> baselines = new ArrayList<>(orderedNeed.size());
        List<Integer> successIdx = new ArrayList<>();
        List<Integer> unconfirmed = new ArrayList<>();
        for (int op = 0; op < orderedNeed.size(); op++) {
            int pi = orderedNeed.get(op);
            opWrites.add(replayFull.get(pi));
            baselines.add(planBaselines[pi] != null ? planBaselines[pi] : "");
            if (planSuccess[pi]) successIdx.add(op);
            else if (uncertainReplay.contains(replayFull.get(pi).pos())) unconfirmed.add(op);
        }
        int total = opWrites.size();
        result = new ExecutionResult(successIdx.size(), counts[0], total, cancelled,
            List.copyOf(successIdx), List.copyOf(baselines), counts[1], List.copyOf(unconfirmed));
        boolean ok = !cancelled && counts[0] == 0 && ownedHere()
            && successIdx.size() + counts[1] >= total && unconfirmed.isEmpty();
        if (ok) uncertainReplay.clear();
        running = false;
        persist(opWrites);
        if (owner != null) owner.releasePlacement(this);
        settledCallback.accept(ok && !journalFailed);
    }

    boolean running() { return running; }
    void cancel() { stop = true; }
    ExecutionResult result() { return result; }
    ProgressSnapshot progress() {
        if (!running) return null;
        ProgressSnapshot snap = scheduler.getProgressSnapshot();
        if (snap == null) {
            return new ProgressSnapshot(progressed, total, aggSuccess, aggFailed, aggUnchanged, 0);
        }
        return new ProgressSnapshot(progressed + snap.processed(), total,
            aggSuccess + snap.success(), aggFailed + snap.failed(),
            aggUnchanged + snap.unchanged(), snap.awaiting());
    }

    @Override public void execute() { redo(); }
    @Override public void undo() { replay(true, ignored -> {}); }
    @Override public void redo() { replay(false, ignored -> {}); }
    @Override public String getDescription() { return title; }
    @Override public String getDetailedDescription() { return title + " (" + applied.size() + ")"; }
    @Override public Date getTimestamp() { return new Date(timestamp.getTime()); }
}
