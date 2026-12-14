package com.plot.plugin.bridge;

import com.plot.api.world.*;
import com.plot.core.command.*;
import com.plot.core.command.commands.*;
import com.plot.core.context.*;
import com.plot.core.model.Project;
import com.plot.infrastructure.event.block.GhostBlockManager;
import com.plot.plugin.pattern.*;
import com.plot.plugin.pattern.ui.PatternActions;
import com.plot.plugin.pattern.ui.PatternPluginState;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.List;
import static com.plot.plugin.bridge.SlabChecks.check;

final class RegressionChecks extends SafetyChecks {
    private final ApplicationContext app = ApplicationContext.getInstance();
    private final PatternPluginState state = new PatternPluginState();
    private final IBlockProjectionService projection = (IBlockProjectionService) Proxy.newProxyInstance(
        getClass().getClassLoader(), new Class<?>[]{IBlockProjectionService.class}, (p, m, args) -> {
            if (m.getName().equals("checkWorldModificationReadiness")) return PlacementReadiness.ok();
            if (m.getName().equals("getSetBlockArgumentAt")) return before((net.minecraft.util.math.BlockPos) args[0]);
            throw new AssertionError(m.getName());
        });
    private int value;
    private final Command edit = new Command() {
        public void execute() { value++; }
        public void undo() { value--; }
        public void redo() { execute(); }
        public String getDescription() { return "edit"; }
        public String getDetailedDescription() { return "edit"; }
    };

    private void project(int scenario) throws Exception {
        var old = app.getCurrentProject();
        var data = app.getAppState();
        Path file = Files.createTempDirectory("plot-history").resolve("a.json");
        try {
            app.setCurrentProject(new Project("test"));
            Project.saveToFile(data, file);
            var initial = app.getCurrentProject();
            long stamp = history.generation();
            if (scenario == 145) {
                check(history.execute(edit) && history.execute(edit) && history.undo());
                Project.saveToFile(data, file.resolveSibling("./a.json"));
                check(app.getCurrentProject() != initial && history.generation() == stamp);
                app.setCurrentProject(Project.captureFromAppState(data));
                var saveSnapshot = com.plot.core.model.ProjectSession.class.getDeclaredMethod(
                    "saveSnapshot", ApplicationContext.class, Path.class);
                saveSnapshot.setAccessible(true);
                Path autosave = file.resolveSibling("default.json");
                saveSnapshot.invoke(null, app, autosave);
                check(Files.isRegularFile(autosave) && history.generation() == stamp);
                check(Path.of(data.getCurrentProject().getFilePath()).normalize().equals(file.normalize()));
                check(history.size() == 2 && history.canUndo() && history.canRedo());
                check(history.redo() && value == 2 && history.undo() && value == 1);
            } else if (scenario == 146) {
                check(history.execute(edit));
                Project.loadFromFile(data, file);
                check(initial.getId().equals(app.getCurrentProject().getId()));
                check(history.size() == 0 && history.generation() != stamp);
                check(history.execute(edit));
                Project.saveToFile(data, file.resolveSibling("b.json"));
                check(history.size() == 0 && file.toString().equals(app.getCurrentProject().getSavedFromPath()));
            } else {
                start();
                queue.tickForTest();
                Project.saveToFile(data, file);
                check(history.generation() == stamp && !history.editsAllowed());
                drain();
                check(sends == 45 && history.peekUndoCommand() == build && build.result().isFullSuccess());
            }
        } finally {
            app.setCurrentProject(old);
        }
    }

    void save() throws Exception { project(145); }
    void reload() throws Exception { project(146); }
    void saveDuringBuild() throws Exception { project(147); }

    private PatternActions preview() {
        var coordinates = (ICoordinateService) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{ICoordinateService.class}, (p, m, args) -> {
                if (m.getName().equals("captureProjection")) return WorldProjectionSnapshot.UNKNOWN;
                throw new AssertionError(m.getName());
            });
        var host = new PluginContext(app.getAppState(), history, app.getEventBus(), app.getToolManager(),
            coordinates, GhostBlockManager.createIsolatedForTest(), queue, projection);
        var result = new PatternGenerationResult();
        result.placementRecords.put(first, new BlockRecord(first, AIR, "minecraft:stone"));
        var key = PatternPreviewKey.capture(List.of(), state.getProjectRevision(), coordinates);
        state.setGenerationSnapshot(new PatternGenerationSnapshot(key, result));
        var actions = new PatternActions(host, state, new Object());
        check(actions.hasValidPreview());
        return actions;
    }

    void pattern() {
        preview().buildInWorld();
        check(queue.isBusy() && !history.editsAllowed() && history.size() == 0);
        drain();
        check(sends == 1 && "minecraft:stone".equals(before(first)) && state.getGenerationSnapshot() == null);
        check(history.peekUndoCommand() instanceof PatternGenerateCommand && history.size() == 1);
        check(history.undo());
        drain();
        check(AIR.equals(before(first)));
    }

    void blocked() {
        var pattern = preview();
        history.reservePlacement(edit);
        pattern.buildInWorld();
        check(!queue.isBusy() && sends == 0);
        history.releasePlacement(edit);
        history.beginTransaction();
        pattern.buildInWorld();
        check(!queue.isBusy() && sends == 0);
        history.rollbackTransaction();
        start();
        drain();
        fail = true;
        check(history.undo() && history.replayPending());
        pattern.buildInWorld();
        drain();
        check(history.recoveryRequired() && sends == 89);
        pattern.buildInWorld();
        check(!queue.isBusy() && sends == 89 && pattern.hasValidPreview());
        fail = false;
        check(history.retryRecovery());
        drain();
    }

    void mixed() {
        start();
        drain();
        var road = new GenerateRoadCommand(List.of(new BlockRecord(first, before(first), "minecraft:stone")),
            projection, queue);
        history.schedulePlacement(road, road::executeScheduled, record -> {
            check(road.hasAppliedRecords());
            record.run();
        });
        drain();
        check(history.peekUndoCommand() == road && "minecraft:stone".equals(before(first)));
        check(history.execute(edit));
        check(!history.jumpTo(-1) && history.getCurrentIndex() == 2 && value == 1);
        check(!queue.isBusy() && sends == 46 && history.jumpTo(1) && value == 0);
        check(!history.jumpTo(0) && history.getCurrentIndex() == 1 && !queue.isBusy());
        check(history.undo());
        drain();
        check(!history.jumpTo(2) && history.getCurrentIndex() == 0 && !queue.isBusy());
    }

    public static void main(String[] args) throws Exception {
        new RegressionChecks().save(); System.out.println("B145 passed");
        new RegressionChecks().reload(); System.out.println("B146 passed");
        new RegressionChecks().saveDuringBuild(); System.out.println("B147 passed");
        new RegressionChecks().pattern(); System.out.println("B148 passed");
        new RegressionChecks().blocked(); System.out.println("B149 passed");
        new RegressionChecks().mixed(); System.out.println("B150 passed");
    }
}
