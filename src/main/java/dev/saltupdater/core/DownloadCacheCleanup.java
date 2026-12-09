package dev.saltupdater.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/** Finds and safely removes download packages that are no longer needed. */
public final class DownloadCacheCleanup {
    public record Candidate(Path file, String pluginId, String version, boolean installed) {
        public String displayPath() {
            return file.toAbsolutePath().normalize().toString();
        }
    }

    private DownloadCacheCleanup() {
    }

    /**
     * Conservative scan: packages for installed plugins whose version is not
     * newer, plus valid packages for plugins that are no longer installed, are
     * cleanup candidates. Pending newer updates and invalid packages are kept.
     */
    public static List<Candidate> find(AppPaths paths, List<ModRow> rows) {
        return paths == null ? List.of() : find(paths.downloadsDir, rows);
    }

    public static List<Candidate> find(Path downloadsDir, List<ModRow> rows) {
        if (downloadsDir == null || !Files.isDirectory(downloadsDir)) {
            return List.of();
        }
        Map<String, String> installed = new HashMap<>();
        if (rows != null) {
            for (ModRow row : rows) {
                if (row != null && row.mod != null) {
                    installed.put(row.mod.id, row.mod.version);
                }
            }
        }
        PackageValidator validator = new PackageValidator();
        List<Candidate> result = new ArrayList<>();
        try (Stream<Path> stream = Files.list(downloadsDir)) {
            for (Path file : stream.toList()) {
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                        || !file.getFileName().toString().toLowerCase(java.util.Locale.ROOT)
                        .endsWith(".spmod")) {
                    continue;
                }
                PackageValidator.PackageInfo info;
                try {
                    info = validator.inspectNew(file, null);
                } catch (UpdateError invalid) {
                    continue;
                }
                String current = installed.get(info.id());
                if (current != null) {
                    Version packageVersion = Version.parse(info.version());
                    Version currentVersion = Version.parse(current);
                    if (packageVersion == null || currentVersion == null
                            || packageVersion.compareTo(currentVersion) > 0) {
                        // A newer package may be a pending update.
                        continue;
                    }
                }
                // An uninstalled plugin's valid package is often a leftover
                // market download; include it for explicit user confirmation.
                result.add(new Candidate(file, info.id(), info.version(), current != null));
            }
        } catch (IOException ignored) {
            return List.of();
        }
        result.sort(java.util.Comparator.comparing(Candidate::displayPath));
        return result;
    }

    /** Deletes only a direct, regular file inside the downloads directory. */
    public static boolean delete(Path downloadsDir, Candidate candidate) {
        if (downloadsDir == null || candidate == null) {
            return false;
        }
        try {
            Path root = downloadsDir.toAbsolutePath().normalize();
            Path target = candidate.file().toAbsolutePath().normalize();
            if (!target.startsWith(root) || target.equals(root)
                    || !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)
                    || !target.getFileName().toString().toLowerCase(java.util.Locale.ROOT)
                    .endsWith(".spmod")) {
                return false;
            }
            return Files.deleteIfExists(target);
        } catch (IOException ignored) {
            return false;
        }
    }
}
