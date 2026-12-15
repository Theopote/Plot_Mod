package com.plot.plugin.bridge;

import org.junit.jupiter.api.Test;

final class WaterPierDesignerTest {
    @Test void w325_missingShaft() { WaterPierChecks.w325_missingShaft(); }
    @Test void w326_redoGround() { WaterPierChecks.w326_redoGround(); }
    @Test void w327_partialRedo() { WaterPierChecks.w327_partialRedo(); }
    @Test void w328_caveAir() { WaterPierChecks.w328_caveAir(); }
    @Test void w329_sourceBed() { WaterPierChecks.w329_sourceBed(); }
    @Test void w330_notSurface() { WaterPierChecks.w330_notSurface(); }
    @Test void w331_steppedBed() { WaterPierChecks.w331_steppedBed(); }
    @Test void w332_spanWater() { WaterPierChecks.w332_spanWater(); }
    @Test void w333_rejectedFluids() { WaterPierChecks.w333_rejectedFluids(); }
    @Test void w334_noBed() { WaterPierChecks.w334_noBed(); }
    @Test void w335_pierOnly() { WaterPierChecks.w335_pierOnly(); }
    @Test void w336_staleWater() { WaterPierChecks.w336_staleWater(); }
    @Test void w337_buildChange() { WaterPierChecks.w337_buildChange(); }
    @Test void w338_undoWater() { WaterPierChecks.w338_undoWater(); }
    @Test void w339_redoPartial() { WaterPierChecks.w339_redoPartial(); }
    @Test void w340_unconfirmed() { WaterPierChecks.w340_unconfirmed(); }
    @Test void w341_budget() { WaterPierChecks.w341_budget(); }
    @Test void w342_landRegression() { WaterPierChecks.w342_landRegression(); }
    @Test void w343_order() { WaterPierChecks.w343_order(); }
}
