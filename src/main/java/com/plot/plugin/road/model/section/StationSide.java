package com.plot.plugin.road.model.section;

/**
 * Ownership side for a mandatory cross-section station event at a geometry-local sample.
 */
public enum StationSide {
    /** Ordinary unique station at this local. */
    NORMAL,
    /** Just before a STEP change (previous section). */
    STEP_ENTER,
    /** At/after a STEP change (new section). */
    STEP_LEAVE,
    /** LOOP seam on the canonical-0 side. */
    LOOP_ZERO,
    /** LOOP seam on the canonical-L side. */
    LOOP_LENGTH
}
