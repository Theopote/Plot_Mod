package com.plot.plugin.road.model.section;

import com.plot.plugin.road.model.Road;

/**
 * Consumer-facing validity of a road's variable cross-section definition.
 * Illegal data must not silently fall back to the base section.
 */
public enum VariableCrossSectionStatus {
    /** No variable stations authored — use the fixed base section. */
    UNIFORM,
    /** Non-empty, strictly increasing stations — safe to resolve. */
    VARIABLE_VALID,
    /** Authored stations that fail validation (e.g. duplicate chainage). */
    VARIABLE_INVALID;

    public static VariableCrossSectionStatus of(Road road) {
        if (road == null || road.getVariableCrossSections() == null
                || road.getVariableCrossSections().isEmpty()) {
            return UNIFORM;
        }
        RoadVariableCrossSections variable = road.getVariableCrossSections();
        if (!variable.isValid() || variable.sortedStations().isEmpty()) {
            return VARIABLE_INVALID;
        }
        return VARIABLE_VALID;
    }

    public boolean isVariableValid() {
        return this == VARIABLE_VALID;
    }

    public boolean isInvalid() {
        return this == VARIABLE_INVALID;
    }
}
