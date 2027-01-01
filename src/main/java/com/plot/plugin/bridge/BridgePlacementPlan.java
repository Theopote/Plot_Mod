package com.plot.plugin.bridge;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import com.plot.plugin.bridge.BridgeProject.Diagnostic;
import com.plot.plugin.bridge.BridgeProject.Role;

/** Shared preview/build snapshot. No world access. */
public record BridgePlacementPlan(Key key, UUID job, List<Write> writes, List<Diagnostic> diagnostics,
                                  MaterialStatus materialStatus, BridgeSupports.Snapshot terrain,
                                  Map<Write, Role> roles, boolean importOnly, List<String> warnings) {
    public BridgePlacementPlan(Key key, UUID job, List<Write> writes, List<Diagnostic> diagnostics,
                               MaterialStatus status, BridgeSupports.Snapshot terrain, Map<Write, Role> roles,
                               boolean importOnly) {
        this(key, job, writes, diagnostics, status, terrain, roles, importOnly, List.of());
    }
    public BridgePlacementPlan(Key key, UUID job, List<Write> writes, List<Diagnostic> diagnostics,
                               MaterialStatus status, BridgeSupports.Snapshot terrain, Map<Write, Role> roles) {
        this(key, job, writes, diagnostics, status, terrain, roles, false, List.of());
    }
    public BridgePlacementPlan(Key key, UUID job, List<Write> writes, List<Diagnostic> diagnostics,
                               MaterialStatus status, BridgeSupports.Snapshot terrain) {
        this(key, job, writes, diagnostics, status, terrain, Map.of());
    }

    public int count(Role role) {
        return (int) roles.values().stream().filter(role::equals).count();
    }

    public BridgePlacementPlan(Key key, UUID job, List<Write> writes, List<Diagnostic> diagnostics,
                               MaterialStatus status) {
        this(key,job,writes,diagnostics,status,null);
    }

    public enum MaterialStatus { UNVERIFIED, VERIFIED }

    public BridgePlacementPlan(Key key, UUID job, List<Write> writes, List<Diagnostic> diagnostics) {
        this(key, job, writes, diagnostics, MaterialStatus.UNVERIFIED);
    }

    public record Key(String project, UUID bridge, long revision, String world, String dimension,
                      String session, String projection, String terrain, String materials,
                      String algorithm, String policy) {
        public Key {
            Objects.requireNonNull(bridge);
            if (revision < 1 || List.of(project, world, dimension, session, projection, terrain,
                    materials, algorithm, policy).stream().anyMatch(String::isBlank)) {
                throw new IllegalArgumentException("identity");
            }
        }
    }

    public record Write(int x, int y, int z, String state) {
        public Write {
            state = BridgeProject.canonicalState(state);
        }
    }

    private static final Comparator<Write> POSITION = Comparator.comparingInt(Write::x)
        .thenComparingInt(Write::y).thenComparingInt(Write::z);

    public BridgePlacementPlan {
        Objects.requireNonNull(key);
        Objects.requireNonNull(job);
        Objects.requireNonNull(materialStatus);
        // The design volume limit is much larger than the formal write budget.
        if (writes.size() > SlabPlanner.MAX_WRITES) throw new IllegalArgumentException("budget");
        if (roles.size() > writes.size()) throw new IllegalArgumentException("role_coverage");
        diagnostics = List.copyOf(diagnostics);
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
        roles = Map.copyOf(roles);
        Comparator<Write> order = terrain == null ? POSITION
            : Comparator.comparingInt((Write w) -> terrain.rank(w)).thenComparing(POSITION);
        writes = List.copyOf(writes).stream().sorted(order).toList();
        BridgeApproachPlanner.assertCutPlanConsistency(terrain == null ? null : terrain.approach(), writes, !roles.isEmpty());
        if (terrain != null && terrain.approach() != null && !terrain.approach().cutKeys().isEmpty()) {
            terrain.validateCutDependencies(key, writes);
        }
        if (!roles.isEmpty() || (terrain != null && terrain.approach() != null && !terrain.approach().cutKeys().isEmpty())) {
            if (roles.size() != writes.size()) throw new IllegalArgumentException("role_coverage");
            for (Write w : writes) {
                Role role = roles.get(w);
                if (role == null || (role == Role.APPROACH_CUT) != BridgeApproachPlanner.AIR.equals(w.state()))
                    throw new IllegalArgumentException("role_coverage");
            }
        }
        for (int i = 1; i < writes.size(); i++) {
            if (POSITION.compare(writes.get(i - 1), writes.get(i)) == 0) {
                throw new IllegalArgumentException("duplicate_position");
            }
        }
    }

    public boolean isUsableFor(Key current, UUID activeJob) {
        return isUsableForPreview(current, activeJob);
    }

    /** Preview-valid plan (may still contain frozen formal cuts). */
    public boolean isUsableForPreview(Key current, UUID activeJob) {
        return materialStatus == MaterialStatus.VERIFIED && key.equals(current) && job.equals(activeJob) && !writes.isEmpty()
            && diagnostics.stream().noneMatch(d -> d.blocking || d == Diagnostic.MATERIAL_UNVERIFIED);
    }

    /** Formal approach CUT AIR present; construction admission is decided by isEligibleForConstruction. */
    public boolean hasFormalCuts() {
        var ap = terrain == null ? null : terrain.approach();
        return ap != null && !ap.isEmpty() && !ap.cutKeys().isEmpty();
    }

    /**
     * Construction eligibility for production paths. Safe formal approach cuts are now
     * eligible for construction alongside the rest of the bridge plan (with full undo).
     */
    public boolean isEligibleForConstruction(Key current, UUID activeJob) {
        return isUsableForPreview(current, activeJob) && hasConstructionEvidence() && !importOnly;
    }

    /** Older snapshots without roles can be inspected, but cannot drive either writer. */
    boolean hasConstructionEvidence() {
        return !writes.isEmpty() && roles.size() == writes.size()
            && (terrain == null || key.terrain().endsWith("/" + terrain.digest()));
    }

    public String writeHash() {
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            for (Write w : writes) {
                String line = w.x + "," + w.y + "," + w.z + ":" + w.state + "\n";
                hash.update(line.getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(hash.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
