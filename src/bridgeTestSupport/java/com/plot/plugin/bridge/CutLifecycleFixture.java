package com.plot.plugin.bridge;

import com.plot.core.command.Command;
import java.lang.reflect.InvocationTargetException;
import java.util.UUID;
import java.util.function.Consumer;

/** JUnit and dedicated GameTest only. No callable test entry in the production artifact. */
final class CutLifecycleFixture {
    private CutLifecycleFixture() {}

    static void start(BridgeBuild job, BridgePlacementPlan plan, UUID token, Consumer<Command> history) {
        if (!plan.hasFormalCuts()) throw new IllegalArgumentException("expected_cut_fixture");
        try {
            var method = BridgeBuild.class.getDeclaredMethod("startUnchecked",
                BridgePlacementPlan.class, UUID.class, Consumer.class);
            method.setAccessible(true);
            method.invoke(job, plan, token, history);
        } catch (InvocationTargetException ex) {
            if (ex.getCause() instanceof RuntimeException cause) throw cause;
            throw new AssertionError(ex.getCause());
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }
}
