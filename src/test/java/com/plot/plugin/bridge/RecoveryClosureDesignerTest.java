package com.plot.plugin.bridge;

import org.junit.jupiter.api.Test;

final class RecoveryClosureDesignerTest {
    @Test void r371_partialJournalPlanIndices() throws Exception {
        RecoveryClosureChecks.r371_partialJournalPlanIndices();
    }
    @Test void r372_undoUnconfirmedLog() throws Exception {
        RecoveryClosureChecks.r372_undoUnconfirmedLog();
    }
    @Test void r373_redoUnconfirmedLog() throws Exception {
        RecoveryClosureChecks.r373_redoUnconfirmedLog();
    }
    @Test void r374_journalProtectsConflict() throws Exception {
        RecoveryClosureChecks.r374_journalProtectsConflict();
    }
    @Test void r375_pierOnlyHistorySettle() {
        RecoveryClosureChecks.r375_pierOnlyHistorySettle();
    }
    @Test void r376_fullPiersNoCapsRedo() {
        RecoveryClosureChecks.r376_fullPiersNoCapsRedo();
    }
    @Test void r377_structureConflictCounts() {
        RecoveryClosureChecks.r377_structureConflictCounts();
    }
    @Test void r378_emptyRedoFinalCheck() {
        RecoveryClosureChecks.r378_emptyRedoFinalCheck();
    }
    @Test void r379_upperOccupancyAligned() {
        RecoveryClosureChecks.r379_upperOccupancyAligned();
    }
    @Test void r380_cursorAfterPartialRedo() {
        RecoveryClosureChecks.r380_cursorAfterPartialRedo();
    }
}
