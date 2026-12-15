package com.plot.plugin.road.manager;

import com.plot.core.context.PluginContext;
import com.plot.core.model.Project;
import com.plot.core.persistence.ContentFingerprint;
import com.plot.core.persistence.ProjectPathResolver;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNetworkFormatException;
import com.plot.plugin.road.model.RoadNetworkHistory;
import com.plot.plugin.road.model.persistence.RoadNetworkPersistence;
import com.plot.utils.PlotI18n;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 道路网络持久化：按工程文件路径关联 networks/*.json。
 *
 * <p>保存时在 client 线程读取 live {@link RoadNetwork} 并 {@link RoadNetworkPersistence#serialize}；
 * 若将来改为异步落盘，应先 {@link RoadNetworkPersistence#snapshot} 再写文件，避免与 UI 编辑交错。
 */
public final class RoadPersistenceManager {
    private static final Logger LOGGER = LoggerFactory.getLogger("Plot/RoadPersistence");
    private static final String DEFAULT_NETWORK_FILE = "default.json";

    private final File dataFolder;
    private final RoadProjectStatus status;
    private final PluginContext host;
    private String currentNetworkFile = DEFAULT_NETWORK_FILE;
    private final ContentFingerprint.Tracker contentFingerprint = new ContentFingerprint.Tracker();

    public RoadPersistenceManager(File dataFolder, RoadProjectStatus status, PluginContext host) {
        this.dataFolder = dataFolder;
        this.status = status;
        this.host = Objects.requireNonNull(host, "host");
    }

    public String getCurrentNetworkFile() {
        return currentNetworkFile;
    }

    public Path getCurrentNetworkPath() {
        return getNetworksDir().resolve(currentNetworkFile);
    }

    public void loadForCurrentProject(
            Consumer<RoadNetwork> onLoaded,
            Runnable onSelectionReset) {
        Project project = host.appState().getCurrentProject();
        if (project != null && project.getFilePath() != null && !project.getFilePath().isBlank()) {
            onProjectLoaded(project.getFilePath(), onLoaded, onSelectionReset);
            return;
        }
        Path file = getNetworksDir().resolve(DEFAULT_NETWORK_FILE);
        if (loadNetworkFile(file, onLoaded, onSelectionReset)) {
            currentNetworkFile = DEFAULT_NETWORK_FILE;
        } else {
            // 加载失败：清空 live 网并绑定目标文件，避免随后保存把旧工程路网写入此 sidecar。
            bindEmptyNetworkOnLoadFailure(DEFAULT_NETWORK_FILE, onLoaded, onSelectionReset);
        }
    }

    public void onProjectLoaded(
            String filePath,
            Consumer<RoadNetwork> onLoaded,
            Runnable onSelectionReset) {
        if (filePath == null || filePath.isBlank()) {
            return;
        }
        String targetFile = ProjectPathResolver.sidecarFileName(filePath);
        Path file = getNetworksDir().resolve(targetFile);
        if (loadNetworkFile(file, onLoaded, onSelectionReset)) {
            currentNetworkFile = targetFile;
        } else {
            // 加载失败仍绑定新工程 sidecar，并用空网替换 live，阻断跨工程污染。
            bindEmptyNetworkOnLoadFailure(targetFile, onLoaded, onSelectionReset);
        }
    }

    private void bindEmptyNetworkOnLoadFailure(
            String targetFile,
            Consumer<RoadNetwork> onLoaded,
            Runnable onSelectionReset) {
        currentNetworkFile = targetFile;
        if (onLoaded != null) {
            onLoaded.accept(new RoadNetwork());
        }
        if (onSelectionReset != null) {
            onSelectionReset.run();
        }
    }

    public void onProjectSaved(String filePath) {
        if (filePath == null || filePath.isBlank()) {
            return;
        }
        currentNetworkFile = ProjectPathResolver.sidecarFileName(filePath);
        status.clear();
    }

    /**
     * 插件 {@code onDisable} 时持久化路网。
     * <p>工程保存走 {@link #onProjectSaved(String)} + {@link #saveNetworkFile}；
     * 切换 Tab（{@code onDeactivate}）不调用此方法。
     */
    public void saveOnDisable(RoadNetwork network) {
        saveNetworkFile(getCurrentNetworkPath(), network);
    }

    public RoadNetwork loadNetworkFile(
            Path file,
            RoadNetworkHistory history,
            Runnable onSelectionReset) {
        try {
            RoadNetwork loaded = RoadNetworkPersistence.load(file);
            failedLoads.remove(file.toAbsolutePath().normalize());
            history.clear();
            onSelectionReset.run();
            return loaded;
        } catch (IOException e) {
            reportLoadFailure(file, e);
            return null;
        }
    }

    private boolean loadNetworkFile(
            Path file,
            Consumer<RoadNetwork> onLoaded,
            Runnable onSelectionReset) {
        try {
            RoadNetwork loaded = RoadNetworkPersistence.load(file);
            failedLoads.remove(file.toAbsolutePath().normalize());
            onLoaded.accept(loaded);
            onSelectionReset.run();
            return true;
        } catch (IOException e) {
            reportLoadFailure(file, e);
            return false;
        }
    }

    private final java.util.Set<Path> failedLoads = new java.util.HashSet<>();

    private void reportLoadFailure(Path file, IOException e) {
        failedLoads.add(file.toAbsolutePath().normalize());
        LOGGER.error("加载道路网络失败: {}", e.getMessage(), e);
        if (e instanceof RoadNetworkFormatException) {
            status.error(e.getMessage());
            return;
        }
        status.error(PlotI18n.tr("plugin.road.network.load_failed", file.getFileName()));
    }

    public boolean saveNetworkFile(Path file, RoadNetwork network) {
        if (file != null && failedLoads.contains(file.toAbsolutePath().normalize())) {
            status.error(PlotI18n.tr("plugin.road.network.save_failed", file.getFileName()));
            return false;
        }
        if (network == null || file == null) {
            return false;
        }
        try {
            String json = RoadNetworkPersistence.serialize(network);
            if (contentFingerprint.isUnchanged(json, file)) {
                LOGGER.debug("路网内容未变，跳过重复保存: {}", file.getFileName());
                return true;
            }
            RoadNetworkPersistence.save(network, file);
            contentFingerprint.markSaved(json, file);
            return true;
        } catch (IOException e) {
            LOGGER.error("保存道路网络失败: {}", e.getMessage(), e);
            status.error(PlotI18n.tr(
                "plugin.road.network.save_failed",
                file.getFileName()));
            return false;
        }
    }

    public Path getNetworksDir() {
        return dataFolder.toPath().resolve("networks");
    }
}
