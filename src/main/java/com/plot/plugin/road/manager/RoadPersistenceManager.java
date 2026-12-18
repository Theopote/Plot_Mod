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
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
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
        Path current = getCurrentNetworkPath();
        if (isLoadBlocked(current)) {
            if (network != null && (!network.getRoads().isEmpty() || !network.getNodes().isEmpty())) {
                LOGGER.warn("插件卸载时目标路网 {} 仍处于损坏保护状态，本会话 {} 条道路/{} 个节点编辑未能自动落盘，原文件已保留未覆盖",
                    current.getFileName(), network.getRoads().size(), network.getNodes().size());
            }
            return;
        }
        saveNetworkFile(current, network);
    }

    public RoadNetwork loadNetworkFile(
            Path file,
            RoadNetworkHistory history,
            Runnable onSelectionReset) {
        try {
            RoadNetwork loaded = RoadNetworkPersistence.load(file);
            failedLoads.remove(canonicalPathKey(file));
            reportLoadMigrationWarnings(file, loaded);
            history.clear();
            onSelectionReset.run();
            return loaded;
        } catch (IOException e) {
            RoadNetwork recovered = tryRecoverFromBackup(file, e);
            if (recovered != null) {
                history.clear();
                onSelectionReset.run();
                return recovered;
            }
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
            failedLoads.remove(canonicalPathKey(file));
            reportLoadMigrationWarnings(file, loaded);
            onLoaded.accept(loaded);
            onSelectionReset.run();
            return true;
        } catch (IOException e) {
            RoadNetwork recovered = tryRecoverFromBackup(file, e);
            if (recovered != null) {
                onLoaded.accept(recovered);
                onSelectionReset.run();
                return true;
            }
            reportLoadFailure(file, e);
            return false;
        }
    }

    private void reportLoadMigrationWarnings(Path file, RoadNetwork loaded) {
        if (loaded == null || loaded.getLoadMigrationWarnings().isEmpty()) {
            return;
        }
        String joined = String.join("；", loaded.getLoadMigrationWarnings());
        LOGGER.warn("加载路网 {} 时触发旧版兼容迁移: {}", file != null ? file.getFileName() : "", joined);
        status.warning(joined);
    }

    private static final DateTimeFormatter CORRUPT_TIMESTAMP =
        DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private final java.util.Set<Path> failedLoads = new java.util.HashSet<>();

    /** R2-09: 使用真实路径作为封锁键，避免符号链接或 Windows 大小写差异绕过保护门。 */
    private static Path canonicalPathKey(Path file) {
        if (file == null) {
            return null;
        }
        Path normalized = file.toAbsolutePath().normalize();
        try {
            return normalized.toRealPath();
        } catch (IOException ignored) {
            return normalized;
        }
    }

    public boolean isLoadBlocked(Path file) {
        Path key = canonicalPathKey(file);
        return key != null && failedLoads.contains(key);
    }

    public boolean isCurrentLoadBlocked() {
        return isLoadBlocked(getCurrentNetworkPath());
    }

    /**
     * M-01 恢复出口 1：将损坏原件改名隔离为 {@code .corrupt-<时间>}，解除封锁并允许本会话正常落盘。
     * @return 隔离后的文件路径；若原文件不存在则返回 null（仍解除封锁）。
     */
    public Path quarantineCorruptAndAllowSave(Path file) throws IOException {
        if (file == null) {
            return null;
        }
        Path key = canonicalPathKey(file);
        Path quarantined = null;
        if (Files.exists(file)) {
            quarantined = buildQuarantinePath(file);
            Files.move(file, quarantined, StandardCopyOption.REPLACE_EXISTING);
            LOGGER.warn("已将损坏路网原件隔离至 {}", quarantined.getFileName());
        }
        failedLoads.remove(key);
        failedLoads.remove(file.toAbsolutePath().normalize());
        status.warning("已隔离损坏原件"
            + (quarantined != null ? " (" + quarantined.getFileName() + ")" : "")
            + "，当前编辑现可正常保存");
        return quarantined;
    }

    /**
     * M-01 恢复出口 2（需调用方显式二次确认）：放弃坏文件保护并强制覆盖写入当前路网。
     */
    public boolean forceOverwriteFailedFile(Path file, RoadNetwork network) {
        if (file == null || network == null) {
            return false;
        }
        failedLoads.remove(canonicalPathKey(file));
        failedLoads.remove(file.toAbsolutePath().normalize());
        return saveNetworkFile(file, network);
    }

    private RoadNetwork tryRecoverFromBackup(Path file, IOException originalError) {
        if (file == null || file.getFileName() == null) {
            return null;
        }
        Path backup = file.resolveSibling(file.getFileName().toString() + ".bak");
        if (!Files.isRegularFile(backup)) {
            return null;
        }
        try {
            RoadNetwork recovered = RoadNetworkPersistence.load(backup);
            Path quarantined = null;
            if (Files.exists(file)) {
                quarantined = buildQuarantinePath(file);
                Files.move(file, quarantined, StandardCopyOption.REPLACE_EXISTING);
            }
            failedLoads.remove(canonicalPathKey(file));
            failedLoads.remove(file.toAbsolutePath().normalize());
            String detail = "原路网 " + file.getFileName() + " 损坏"
                + (quarantined != null ? "（已隔离至 " + quarantined.getFileName() + "）" : "")
                + "，已自动从 " + backup.getFileName() + " 恢复，后续保存将正常落盘";
            LOGGER.warn("{}；原始错误: {}", detail, originalError.getMessage());
            status.warning(detail);
            return recovered;
        } catch (IOException backupError) {
            LOGGER.warn("尝试从备份 {} 恢复失败: {}", backup.getFileName(), backupError.getMessage());
            return null;
        }
    }

    private static Path buildQuarantinePath(Path file) {
        String stamp = LocalDateTime.now().format(CORRUPT_TIMESTAMP);
        String baseName = file.getFileName().toString() + ".corrupt-" + stamp;
        Path candidate = file.resolveSibling(baseName);
        int suffix = 1;
        while (Files.exists(candidate)) {
            candidate = file.resolveSibling(baseName + "-" + suffix++);
        }
        return candidate;
    }

    private void reportLoadFailure(Path file, IOException e) {
        Path key = canonicalPathKey(file);
        if (key != null) {
            failedLoads.add(key);
        }
        LOGGER.error("加载道路网络失败: {}", e.getMessage(), e);
        String detail = e.getMessage();
        if (e instanceof RoadNetworkFormatException && detail != null && !detail.isBlank()) {
            status.error(detail + "（原文件已保护未覆盖，当前编辑暂不可自动覆盖原件）");
            return;
        }
        String base = PlotI18n.tr("plugin.road.network.load_failed", file.getFileName());
        if (detail != null && !detail.isBlank()) {
            status.error(base + ": " + detail + "（原文件已保护未覆盖）");
        } else {
            status.error(base + "（原文件已保护未覆盖）");
        }
    }

    public boolean saveNetworkFile(Path file, RoadNetwork network) {
        if (file != null && isLoadBlocked(file)) {
            status.error("原文件 " + file.getFileName()
                + " 加载失败已保护未覆盖，本会话编辑尚未落盘；请先隔离/修复坏文件或另存后再保存");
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
            String detail = e.getMessage();
            String base = PlotI18n.tr("plugin.road.network.save_failed", file.getFileName());
            status.error(detail != null && !detail.isBlank() ? base + ": " + detail : base);
            return false;
        }
    }

    public Path getNetworksDir() {
        return dataFolder.toPath().resolve("networks");
    }
}
