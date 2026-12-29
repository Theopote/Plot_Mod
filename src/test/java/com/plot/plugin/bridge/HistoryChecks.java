package com.plot.plugin.bridge;

import com.plot.core.command.Command;
import com.plot.core.context.ApplicationContext;
import com.plot.core.layer.Layer;
import com.plot.core.model.Project;
import com.plot.ui.panel.layer.LayerEditHistory;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicReference;
import static com.plot.plugin.bridge.SlabChecks.*;

final class HistoryChecks extends SafetyChecks {
    private int value;
    private final Command edit = new Command() {
        public void execute() { value++; }
        public void undo() { value--; }
        public void redo() { execute(); }
        public String getDescription() { return "edit"; }
        public String getDetailedDescription() { return getDescription(); }
    };

    void redoBranch() {
        start();
        drain();
        check(history.undo());
        drain();
        fail = true;
        check(history.redo());
        drain();
        check(history.recoveryRequired() && !history.execute(edit) && value == 0);
        check(history.size() == 1 && history.canRedo() && !history.undo());
        fail = false;
        check(history.retryRecovery());
        drain();
        check(history.editsAllowed() && sends == 135 && before(first).equals(SURFACE));
    }

    void undoBranch() {
        check(history.execute(edit));
        start();
        drain();
        fail = true;
        check(history.undo());
        drain();
        check(history.recoveryRequired() && !history.redo() && !history.jumpTo(-1));
        check(!history.execute(edit) && value == 1 && history.peekUndoCommand() == build);
        fail = false;
        check(history.undo());
        drain();
        check(history.getCurrentIndex() == 0 && before(first).equals(AIR));
    }

    void jump() {
        check(history.execute(edit));
        start();
        drain();
        check(history.execute(edit) && history.jumpTo(-1));
        check(history.getCurrentIndex() == 1 && value == 1 && !history.jumpTo(0));
        drain();
        check(value == 0 && history.getCurrentIndex() == -1 && before(first).equals(AIR));
        check(history.jumpTo(2) && value == 1);
        drain();
        check(value == 2 && history.getCurrentIndex() == 2 && before(first).equals(SURFACE));
    }

    void jumpFailure() {
        check(history.execute(edit));
        start();
        drain();
        fail = true;
        check(history.jumpTo(-1));
        drain();
        check(history.getCurrentIndex() == 1 && value == 1 && history.recoveryRequired());
        fail = false;
        check(history.retryRecovery());
        drain();
        check(history.getCurrentIndex() == 0 && value == 1);
        // Jump across two adjacent async commands without waiting for a second click.
        check(history.redo());
        drain();
        var next = new BridgeBuild(queue, this, plan.key(), "second");
        var secondPlan = plan(design(0, 4, 45, 4, 1, 1));
        next.startOwned(secondPlan, JOB, history);
        drain();
        check(history.jumpTo(-1));
        drain();
        check(value == 0 && history.getCurrentIndex() == -1 && world.values().stream().allMatch(AIR::equals));
    }

    void layers() {
        var app = ApplicationContext.getInstance();
        app.initialize();
        var manager = app.getAppState().getLayerManager();
        var layer = new Layer("history test");
        boolean wasEmpty = manager.getLayers().isEmpty();
        manager.addLayer(layer);
        try {
            start();
            drain();
            check(history.undo() && !LayerEditHistory.editable());
            var color = LayerEditHistory.LayerColorState.capture(layer);
            layer.setColor(java.awt.Color.MAGENTA);
            LayerEditHistory.commitColorEdit(layer, color, LayerEditHistory.LayerColorState.capture(layer));
            check(layer.getColor().equals(color.layerColor()));
            var style = LayerEditHistory.LayerLineStyleState.capture(layer);
            var replacement = new com.plot.core.graphics.style.LineStyle();
            replacement.setWidth(9);
            layer.setLineStyle(replacement);
            LayerEditHistory.commitLineStyleEdit(layer, style, LayerEditHistory.LayerLineStyleState.capture(layer));
            check(layer.getLineStyle().getWidth() == style.lineStyle().getWidth());
            boolean locked = layer.isLocked();
            layer.setLocked(!locked);
            LayerEditHistory.commitProperty(layer.getId(), "locked", locked, !locked);
            check(layer.isLocked() == locked && history.size() == 1);
            drain();
        } finally {
            if (wasEmpty) manager.clear();
            else manager.removeLayer(layer);
        }
    }

    void legacy() {
        var completion = new AtomicReference<Runnable>();
        history.schedulePlacement(edit, completion::set, Runnable::run);
        check(!history.execute(edit) && !history.undo());
        edit.execute();
        completion.get().run();
        check(history.peekUndoCommand() == edit && history.undo() && value == 0);
    }

    void reservation() {
        start();
        history.beginTransaction();
        check(!history.execute(edit) && !history.jumpTo(-1));
        drain();
        history.rollbackTransaction();
        check(history.size() == 1 && history.peekUndoCommand() == build && value == 0);
    }

    void switchOwner() {
        var app = ApplicationContext.getInstance();
        var previous = app.getCurrentProject();
        try {
            check(history.execute(edit));
            start();
            drain();
            check(history.jumpTo(-1));
            queue.tickForTest();
            app.setCurrentProject(new Project("new owner"));
            drain();
            check(history.size() == 0 && value == 1 && !history.recoveryRequired());
            check(history.execute(edit));
            history.clear();
            check(history.size() == 0 && history.editsAllowed());
        } finally {
            app.setCurrentProject(previous);
        }
    }

    void journal() throws Exception {
        Path dir = Files.createTempDirectory("plot-recovery");
        build.withJournal(new BridgeRecovery(dir));
        delay = true;
        start();
        drain();
        try (var files = Files.list(dir)) {
            Path path = files.filter(pth -> pth.toString().endsWith(".json")).findFirst().orElseThrow();
            var entry = new BridgeRecovery(dir).read(path);
            check(entry.belongsTo(plan.key()) && entry.planHash().equals(plan.writeHash()));
            check(!entry.belongsTo(key(BridgeProject.Design.draft("other"))));
            check(entry.confirmedWrites().size() == 39 && entry.unconfirmedWrites().size() == 1);
            var write = entry.unconfirmedWrites().getFirst();
            check(write.position().equals(first) && write.before().equals(AIR) && write.target().equals(SURFACE));
        }
    }

    void overlap() throws Exception {
        Path dir = Files.createTempDirectory("plot-overlap");
        build.withJournal(new BridgeRecovery(dir));
        delay = true;
        start();
        drain();
        history.clear();
        var next = new BridgeBuild(queue, this, plan.key(), "retry").withJournal(new BridgeRecovery(dir));
        try {
            next.startOwned(plan, JOB, history);
            throw new AssertionError("reissued");
        } catch (IllegalStateException expected) {
            check("review_writes".equals(expected.getMessage()) && sends == 40 && history.editsAllowed());
        }
    }

    void disable() {
        var runtime = new BridgeRuntime(ApplicationContext.getInstance().createPluginContext(), null);
        runtime.start(build, plan, JOB);
        queue.tickForTest();
        runtime.dispose();
        drain();
        check(history.peekUndoCommand() == build && sends == 40 && history.undo());
        drain();
        check(sends == 80 && world.values().stream().allMatch(AIR::equals));
    }

    void clean() throws Exception {
        Path dir = Files.createTempDirectory("plot-clean");
        build.withJournal(new BridgeRecovery(dir));
        jump();
        try (var files = Files.list(dir)) { check(files.noneMatch(pth -> pth.toString().endsWith(".json"))); }
    }

    public static void main(String[] args) throws Exception {
        new HistoryChecks().redoBranch(); System.out.println("B133 passed");
        new HistoryChecks().undoBranch(); System.out.println("B134 passed");
        new HistoryChecks().jump(); System.out.println("B135 passed");
        new HistoryChecks().jumpFailure(); System.out.println("B136 passed");
        new HistoryChecks().layers(); System.out.println("B137 passed");
        new HistoryChecks().legacy(); System.out.println("B138 passed");
        new HistoryChecks().reservation(); System.out.println("B139 passed");
        new HistoryChecks().switchOwner(); System.out.println("B140 passed");
        new HistoryChecks().journal(); System.out.println("B141 passed");
        new HistoryChecks().overlap(); System.out.println("B142 passed");
        new HistoryChecks().disable(); System.out.println("B143 passed");
        new HistoryChecks().clean(); System.out.println("B144 passed");
    }
}
