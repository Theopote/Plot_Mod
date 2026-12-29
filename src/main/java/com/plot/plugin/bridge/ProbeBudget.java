package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeSupports.Cell;
import com.plot.plugin.bridge.BridgeSupports.Problem;

/**
 * Shared terrain probe / column budget for one formal plan (piers + abutments).
 * One {@link #READ_LIMIT} and one {@link #MAX_COLUMNS} across both appends.
 */
final class ProbeBudget {
    static final int READ_LIMIT = 65536;
    static final int MAX_COLUMNS = 1024;

    private int reads;
    private int columns;

    int reads() { return reads; }
    int columns() { return columns; }

    /** Test helper: pretends this many reads/columns were already consumed. */
    ProbeBudget seed(int usedReads, int usedColumns) {
        this.reads = usedReads;
        this.columns = usedColumns;
        return this;
    }

    void column(Cell c) {
        if (++columns > MAX_COLUMNS) throw new Problem("terrain_budget", c);
    }

    void read(Cell c) {
        if (++reads > READ_LIMIT) throw new Problem("terrain_budget", c);
    }
}
