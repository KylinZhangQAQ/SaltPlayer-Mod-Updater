package dev.saltupdater.core;

import com.xuncorp.spw.workshop.api.PluginContext;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Resolves the workshop layout from the plugin installation path:
 * <pre>
 * workshop/
 *   plugins/&lt;artifact&gt;/...
 *   data/&lt;plugin-id&gt;/
 * </pre>
 * MSIX redirects %APPDATA% for the packaged process.  The Java side uses the
 * logical path, while the detached PowerShell installer must use the physical
 * LocalCache path, so both are exposed here.
 */
public final class AppPaths {
    public final PluginContext context;
    public final Path pluginPath;
    public final Path pluginsRoot;
    public final Path workshopRoot;
    public final Path dataDir;
    public final Path updatesDir;
    public final Path downloadsDir;
    public final Path importsDir;
    public final Path backupsDir;
    public final Path jobsDir;
    public final Path logsDir;
    public final Path logFile;
    public final Path repoFile;
    public final Path stateFile;
    public final Path ignoreFile;
    public final Path installScript;
    public final Path restartHistoryFile;
    public final Path pendingRestartFile;
    public final Path pendingImportsFile;

    public final Path physicalPluginsRoot;
    public final Path physicalDataDir;
    public final Path physicalLogsDir;
    public final Path physicalUpdatesDir;
    public final Path physicalDownloadsDir;
    public final Path physicalImportsDir;
    public final Path physicalBackupsDir;
    public final Path physicalJobsDir;
    public final Path physicalInstallScript;

    private final Path logicalRoamingRoot;
    private final Path physicalRoamingRoot;

    private AppPaths(PluginContext context, Path pluginPath, Path pluginsRoot) {
        this.context = context;
        this.pluginPath = pluginPath;
        this.pluginsRoot = pluginsRoot;
        this.workshopRoot = pluginsRoot.getParent() == null ? pluginsRoot : pluginsRoot.getParent();
        this.dataDir = dataDirectory(context, workshopRoot);
        this.updatesDir = dataDir.resolve("updates");
        this.downloadsDir = updatesDir.resolve("downloads");
        this.importsDir = updatesDir.resolve("imports");
        this.backupsDir = updatesDir.resolve("backups");
        this.jobsDir = updatesDir.resolve("jobs");
        this.logsDir = dataDir.resolve("logs");
        this.logFile = logsDir.resolve("updater.log");
        this.repoFile = dataDir.resolve("repos.json");
        this.stateFile = dataDir.resolve("state.json");
        this.ignoreFile = dataDir.resolve("ignore.json");
        this.installScript = updatesDir.resolve("install.ps1");
        this.restartHistoryFile = updatesDir.resolve("restart-history.txt");
        this.pendingRestartFile = updatesDir.resolve("pending-restart.json");
        this.pendingImportsFile = updatesDir.resolve("pending-imports.json");

        this.logicalRoamingRoot = detectLogicalRoaming();
        this.physicalRoamingRoot = detectPhysicalRoaming(logicalRoamingRoot, pluginPath);
        this.physicalPluginsRoot = toPhysical(pluginsRoot);
        this.physicalDataDir = toPhysical(dataDir);
        this.physicalLogsDir = toPhysical(logsDir);
        this.physicalUpdatesDir = toPhysical(updatesDir);
        this.physicalDownloadsDir = toPhysical(downloadsDir);
        this.physicalImportsDir = toPhysical(importsDir);
        this.physicalBackupsDir = toPhysical(backupsDir);
        this.physicalJobsDir = toPhysical(jobsDir);
        this.physicalInstallScript = toPhysical(installScript);
    }

    public static AppPaths create(PluginContext context) throws IOException {
        Path pluginPath = Path.of(context.getPluginPath()).toAbsolutePath().normalize();
        Path pluginsRoot;
        String overrideRoot = System.getProperty("spw.updater.pluginsRoot", "");
        if (!overrideRoot.isBlank()) {
            pluginsRoot = Path.of(overrideRoot).toAbsolutePath().normalize();
        } else {
            pluginsRoot = Files.isDirectory(pluginPath) ? pluginPath.getParent() : pluginPath.getParent();
        }
        if (pluginsRoot == null) {
            throw new IOException("无法从插件路径推导模组目录: " + pluginPath);
        }
        AppPaths paths = new AppPaths(context, pluginPath, pluginsRoot);
        paths.ensureDirectories();
        return paths;
    }

    private static Path dataDirectory(PluginContext context, Path workshopRoot) {
        String override = System.getProperty("spw.updater.dataDir", "");
        if (!override.isBlank()) {
            return Path.of(override).toAbsolutePath().normalize();
        }
        if (workshopRoot != null && workshopRoot.getFileName() != null
                && "workshop".equalsIgnoreCase(workshopRoot.getFileName().toString())) {
            return workshopRoot.resolve("data").resolve(context.getPluginId());
        }
        return Path.of(System.getProperty("user.home"), ".salt-player-updater", context.getPluginId());
    }

    private void ensureDirectories() throws IOException {
        for (Path directory : new Path[]{dataDir, updatesDir, downloadsDir, importsDir, backupsDir, jobsDir, logsDir}) {
            Files.createDirectories(directory);
        }
    }

    public String pluginVersion() {
        return context.getPluginVersion();
    }

    public boolean isSelf(String pluginId) {
        return context.getPluginId().equals(pluginId);
    }

    private static Path detectLogicalRoaming() {
        String appData = System.getenv("APPDATA");
        if (appData != null && !appData.isBlank()) {
            return Path.of(appData).toAbsolutePath().normalize();
        }
        return null;
    }

    /**
     * Finds the physical LocalCache\Roaming directory that corresponds to the
     * logical %APPDATA% of this packaged process.
     */
    private static Path detectPhysicalRoaming(Path logicalRoaming, Path pluginPath) {
        if (logicalRoaming == null || pluginPath == null) {
            return null;
        }
        String localAppData = System.getenv("LOCALAPPDATA");
        if (localAppData == null || localAppData.isBlank()) {
            return null;
        }
        Path packages = Path.of(localAppData, "Packages");
        if (!Files.isDirectory(packages)) {
            return null;
        }
        Path relative;
        try {
            relative = logicalRoaming.relativize(pluginPath);
        } catch (IllegalArgumentException differentRoot) {
            return null;
        }
        try (Stream<Path> stream = Files.list(packages)) {
            java.util.List<Path> all = stream.filter(Files::isDirectory).toList();
            // Exact relative-path match is the strongest signal and does not
            // depend on the package family name.
            for (Path packageDir : all) {
                Path physical = packageDir.resolve("LocalCache").resolve("Roaming");
                if (Files.exists(physical.resolve(relative))) {
                    return physical;
                }
            }
            java.util.List<Path> candidates = all.stream()
                    .filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).contains("saltplayer")
                            || path.getFileName().toString().toLowerCase(Locale.ROOT).contains("sakawish"))
                    .toList();
            // Fallback: if the exact relative path does not exist yet, use the
            // Salt Player package's roaming dir.
            for (Path packageDir : candidates) {
                Path physical = packageDir.resolve("LocalCache").resolve("Roaming");
                if (Files.isDirectory(physical)) {
                    return physical;
                }
            }
        } catch (IOException ignored) {
            // Fall back to logical paths.
        }
        return null;
    }

    private Path toPhysical(Path logical) {
        return mapLogicalToPhysical(logical, logicalRoamingRoot, physicalRoamingRoot);
    }

    /**
     * Maps an MSIX-virtualized logical path under {@code logicalRoot} to its physical
     * {@code LocalCache\Roaming} counterpart so external processes such as Windows Explorer
     * can open the real directory. If the path is not under {@code logicalRoot} or is already
     * physical, returns the normalized path unchanged without duplicating segments.
     */
    public static Path mapLogicalToPhysical(Path logical, Path logicalRoot, Path physicalRoot) {
        if (logical == null) {
            return null;
        }
        Path normalized = logical.toAbsolutePath().normalize();
        if (logicalRoot == null || physicalRoot == null) {
            return normalized;
        }
        Path normLogicalRoot = logicalRoot.toAbsolutePath().normalize();
        Path normPhysicalRoot = physicalRoot.toAbsolutePath().normalize();
        String value = normalized.toString();
        String physBase = normPhysicalRoot.toString();
        // Guard against double-mapping if path is already under physicalRoot.
        if (value.equalsIgnoreCase(physBase)
                || (value.regionMatches(true, 0, physBase, 0, physBase.length())
                && value.length() > physBase.length()
                && (value.charAt(physBase.length()) == '\\' || value.charAt(physBase.length()) == '/'))) {
            return normalized;
        }
        String base = normLogicalRoot.toString();
        if (value.equalsIgnoreCase(base)) {
            return normPhysicalRoot;
        }
        if (value.regionMatches(true, 0, base, 0, base.length())
                && value.length() > base.length()
                && (value.charAt(base.length()) == '\\' || value.charAt(base.length()) == '/')) {
            String rest = value.substring(base.length() + 1);
            return normPhysicalRoot.resolve(rest).normalize();
        }
        return normalized;
    }

    /** Maps any logical path (including plugin install dirs) to an Explorer-openable physical path. */
    public Path openablePath(Path path) {
        return toPhysical(path);
    }

    /** Explorer-openable backups directory (physical LocalCache path on MSIX, logical on Steam/portable). */
    public Path openableBackupsDir() {
        return preferOpenable(physicalBackupsDir, backupsDir);
    }

    /** Explorer-openable updates directory. */
    public Path openableUpdatesDir() {
        return preferOpenable(physicalUpdatesDir, updatesDir);
    }

    /** Explorer-openable imports directory. */
    public Path openableImportsDir() {
        return preferOpenable(physicalImportsDir, importsDir);
    }

    /** Explorer-openable downloads directory. */
    public Path openableDownloadsDir() {
        return preferOpenable(physicalDownloadsDir, downloadsDir);
    }

    /** Explorer-openable plugins root directory. */
    public Path openablePluginsRoot() {
        return preferOpenable(physicalPluginsRoot, pluginsRoot);
    }

    /** Explorer-openable plugin data directory. */
    public Path openableDataDir() {
        return preferOpenable(physicalDataDir, dataDir);
    }

    private static Path preferOpenable(Path physical, Path logical) {
        if (physical != null && Files.isDirectory(physical)) {
            return physical;
        }
        if (physical != null) {
            return physical;
        }
        return logical;
    }

    /**
     * A path Explorer can actually open.  MSIX processes see a redirected,
     * logical %APPDATA% path that Explorer cannot browse, so prefer the
     * LocalCache physical path and fall back to the Steam/portable path.
     */
    public Path openableLogsDir() {
        for (Path candidate : new Path[]{physicalLogsDir, logsDir, fallbackMsixLogs()}) {
            if (candidate != null && Files.isDirectory(candidate)) {
                return candidate;
            }
        }
        return physicalLogsDir != null ? physicalLogsDir : logsDir;
    }

    private Path fallbackMsixLogs() {
        String localAppData = System.getenv("LOCALAPPDATA");
        if (localAppData == null || localAppData.isBlank()) {
            return null;
        }
        Path packages = Path.of(localAppData, "Packages");
        if (!Files.isDirectory(packages)) {
            return null;
        }
        try (Stream<Path> stream = Files.list(packages)) {
            for (Path packageDir : stream.filter(Files::isDirectory).toList()) {
                String name = packageDir.getFileName().toString().toLowerCase(Locale.ROOT);
                if (!name.contains("saltplayer") && !name.contains("sakawish")) {
                    continue;
                }
                Path candidate = packageDir.resolve("LocalCache").resolve("Roaming")
                        .resolve("Salt Player for Windows").resolve("workshop").resolve("data")
                        .resolve(context.getPluginId()).resolve("logs");
                if (Files.isDirectory(candidate)) {
                    return candidate;
                }
            }
        } catch (IOException ignored) {
            // Fall back to logical paths.
        }
        return null;
    }

    /** Package family name for the MSIX install, or empty for portable/Steam. */
    public String packageFamilyName() {
        String normalized = physicalPluginsRoot == null ? "" : physicalPluginsRoot.toString();
        String marker = "\\Packages\\";
        int index = normalized.indexOf(marker);
        if (index < 0) {
            marker = "/Packages/";
            index = normalized.indexOf(marker);
        }
        if (index < 0) {
            return "";
        }
        String rest = normalized.substring(index + marker.length());
        int slash = rest.indexOf('\\');
        if (slash < 0) {
            slash = rest.indexOf('/');
        }
        return slash < 0 ? rest : rest.substring(0, slash);
    }
}
