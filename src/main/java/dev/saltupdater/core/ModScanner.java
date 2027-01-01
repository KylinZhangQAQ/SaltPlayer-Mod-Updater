package dev.saltupdater.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Scans the workshop plugins directory and reads PF4J manifests. */
public final class ModScanner {
    private record PackageCandidate(Path file, String id, String version, Manifest manifest) {
    }

    private final AppPaths paths;
    private final List<String> warnings = new ArrayList<>();
    private final Map<String, List<Path>> duplicatePackageConflicts = new HashMap<>();

    public ModScanner(AppPaths paths) {
        this.paths = paths;
    }

    public List<String> warnings() {
        return List.copyOf(warnings);
    }

    /** Returns map of {@code pluginId -> conflicting .spmod paths} detected during the last scan. */
    public Map<String, List<Path>> duplicatePackageConflicts() {
        Map<String, List<Path>> copy = new HashMap<>();
        for (Map.Entry<String, List<Path>> e : duplicatePackageConflicts.entrySet()) {
            copy.put(e.getKey(), List.copyOf(e.getValue()));
        }
        return copy;
    }

    public List<ModInfo> scan() {
        warnings.clear();
        duplicatePackageConflicts.clear();
        List<ModInfo> result = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        if (!Files.isDirectory(paths.pluginsRoot)) {
            warnings.add("模组目录不存在: " + paths.pluginsRoot);
            return result;
        }
        Set<String> enabled = readEnabledIds();
        Map<String, List<PackageCandidate>> packagesById = new HashMap<>();
        List<Path> packageFiles = listPackages();
        for (Path packageFile : packageFiles) {
            Manifest manifest = readManifestFromZip(packageFile);
            String id = value(manifest, "Plugin-Id");
            String ver = value(manifest, "Plugin-Version");
            if (id != null && !id.isBlank()) {
                packagesById.computeIfAbsent(id.trim(), k -> new ArrayList<>())
                        .add(new PackageCandidate(packageFile, id.trim(), ver == null ? "" : ver.trim(), manifest));
            }
        }
        for (Map.Entry<String, List<PackageCandidate>> entry : packagesById.entrySet()) {
            if (entry.getValue().size() > 1) {
                List<Path> conflictPaths = entry.getValue().stream().map(PackageCandidate::file).toList();
                duplicatePackageConflicts.put(entry.getKey(), conflictPaths);
                String desc = "检测到重复插件包冲突: pluginId=" + entry.getKey()
                        + " packages=" + conflictPaths.stream()
                        .map(p -> p.getFileName().toString())
                        .toList();
                warnings.add(desc);
                Log.warn("[ModScanner] " + desc);
            }
        }

        try (Stream<Path> stream = Files.list(paths.pluginsRoot)) {
            List<Path> directories = stream
                    .filter(Files::isDirectory)
                    .filter(path -> !path.getFileName().toString().startsWith("."))
                    .sorted(Comparator.comparing(path -> path.getFileName().toString().toLowerCase(Locale.ROOT)))
                    .toList();
            for (Path directory : directories) {
                Manifest manifest = readManifest(directory);
                String id = value(manifest, "Plugin-Id");
                String version = value(manifest, "Plugin-Version");
                if (id == null || id.isBlank() || version == null || version.isBlank()) {
                    continue;
                }
                String trimmedId = id.trim();
                String trimmedVersion = version.trim();
                Path packageFile = resolvePackageForDirectory(
                        directory, trimmedId, trimmedVersion, packagesById.get(trimmedId));
                boolean hasConfig = detectHasConfig(manifest, directory, packageFile);
                ModInfo info = new ModInfo(
                        trimmedId,
                        firstNonBlank(value(manifest, "Plugin-Name"), trimmedId),
                        trimmedVersion,
                        firstNonBlank(value(manifest, "Plugin-Provider"), ""),
                        firstNonBlank(value(manifest, "Plugin-Description"), ""),
                        firstNonBlank(value(manifest, "Plugin-Open-Source-Url"), ""),
                        directory.getFileName().toString(),
                        directory,
                        packageFile,
                        enabled == null || enabled.contains(trimmedId),
                        false,
                        hasConfig
                );
                if (seenIds.add(trimmedId)) {
                    result.add(info);
                }
            }
        } catch (IOException failure) {
            warnings.add("扫描模组目录失败: " + failure.getMessage());
            Log.error("扫描模组目录失败", failure);
        }

        // Packages without an extracted directory are still shown so the user
        // can install them, but they cannot be loaded by SPW in that state.
        for (Map.Entry<String, List<PackageCandidate>> entry : packagesById.entrySet()) {
            String id = entry.getKey();
            if (seenIds.contains(id)) {
                continue;
            }
            List<PackageCandidate> candidates = entry.getValue().stream()
                    .filter(c -> c.version() != null && !c.version().isBlank())
                    .toList();
            if (candidates.isEmpty() || !seenIds.add(id)) {
                continue;
            }
            // When multiple package-only archives exist for the same Plugin-Id, never select
            // blindly by lexicographical order (which would pick 1.9.0 over 1.10.0).
            PackageCandidate chosen = candidates.size() == 1
                    ? candidates.get(0)
                    : candidates.stream()
                    .max((a, b) -> {
                        int cmp = Version.parse(a.version()).compareTo(Version.parse(b.version()));
                        if (cmp != 0) return cmp;
                        return a.file().getFileName().toString()
                                .compareToIgnoreCase(b.file().getFileName().toString());
                    })
                    .orElse(candidates.get(0));
            Path packageFile = chosen.file();
            Manifest manifest = chosen.manifest();
            String base = packageFile.getFileName().toString();
            if (base.toLowerCase(Locale.ROOT).endsWith(".spmod")) {
                base = base.substring(0, base.length() - ".spmod".length());
            }
            boolean hasConfig = detectHasConfig(manifest, null, packageFile);
            result.add(new ModInfo(
                    id,
                    firstNonBlank(value(manifest, "Plugin-Name"), id),
                    chosen.version(),
                    firstNonBlank(value(manifest, "Plugin-Provider"), ""),
                    firstNonBlank(value(manifest, "Plugin-Description"), ""),
                    firstNonBlank(value(manifest, "Plugin-Open-Source-Url"), ""),
                    base,
                    null,
                    packageFile,
                    enabled == null || enabled.contains(id),
                    true,
                    hasConfig
            ));
        }

        result.sort(Comparator.comparing(mod -> mod.displayName().toLowerCase(Locale.ROOT)));
        return result;
    }

    /**
     * Associates a {@code .spmod} archive with an extracted plugin directory strictly by
     * matching {@code Plugin-Id} AND {@code Plugin-Version} (never attaching an old-version
     * archive to a newer extracted directory, and never choosing blindly by filename order).
     */
    private Path resolvePackageForDirectory(Path directory, String pluginId, String dirVersion,
                                            List<PackageCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        String expectedSiblingName = directory.getFileName().toString() + ".spmod";
        // 1. Prefer exact sibling <dirName>.spmod (case-insensitive) IF its manifest version matches dirVersion
        for (PackageCandidate c : candidates) {
            if (c.file().getFileName().toString().equalsIgnoreCase(expectedSiblingName)
                    && dirVersion.equals(c.version())) {
                return c.file();
            }
        }
        // 2. Otherwise match by exact Plugin-Version; if uniquely matched, associate it
        List<PackageCandidate> versionMatched = candidates.stream()
                .filter(c -> dirVersion.equals(c.version()))
                .toList();
        if (versionMatched.size() == 1) {
            return versionMatched.get(0).file();
        }
        if (versionMatched.size() > 1) {
            String msg = "目录 " + directory.getFileName() + " 存在多个同版本 .spmod 冲突（pluginId=" + pluginId
                    + " ver=" + dirVersion + "），拒绝盲目关联";
            warnings.add(msg);
            Log.warn("[ModScanner] " + msg);
            return null;
        }
        // 3. No .spmod matches dirVersion -> NEVER attach an old/mismatched .spmod to this directory!
        String msg = "目录 " + directory.getFileName() + "（" + pluginId + " " + dirVersion
                + "）未找到版本匹配的 .spmod（磁盘存在不匹配包），已拒绝错误关联";
        warnings.add(msg);
        Log.warn("[ModScanner] " + msg);
        return null;
    }

    private static boolean detectHasConfig(Manifest manifest, Path directory, Path packageFile) {
        String raw = value(manifest, "Plugin-Has-Config");
        if ("true".equalsIgnoreCase(raw == null ? "" : raw.trim())) {
            return true;
        }
        if (directory != null) {
            if (Files.isRegularFile(directory.resolve("classes").resolve("preference_config.json"))
                    || Files.isRegularFile(directory.resolve("preference_config.json"))) {
                return true;
            }
        }
        if (packageFile != null && Files.isRegularFile(packageFile)) {
            try (ZipFile zip = new ZipFile(packageFile.toFile())) {
                if (zip.getEntry("classes/preference_config.json") != null
                        || zip.getEntry("preference_config.json") != null) {
                    return true;
                }
            } catch (IOException ignored) {
                // Ignore unreadable archive.
            }
        }
        return false;
    }

    private List<Path> listPackages() {
        List<Path> result = new ArrayList<>();
        try (Stream<Path> stream = Files.list(paths.pluginsRoot)) {
            stream.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".spmod"))
                    .sorted()
                    .forEach(result::add);
        } catch (IOException failure) {
            warnings.add("扫描模组包失败: " + failure.getMessage());
        }
        return result;
    }

    private Set<String> readEnabledIds() {
        Path enabledFile = paths.pluginsRoot.resolve("enabled.txt");
        if (!Files.isRegularFile(enabledFile)) {
            return null;
        }
        Set<String> result = new HashSet<>();
        try {
            for (String line : Files.readAllLines(enabledFile, StandardCharsets.UTF_8)) {
                String value = line.trim();
                if (value.startsWith("local:")) {
                    value = value.substring("local:".length());
                }
                if (!value.isEmpty() && !value.startsWith("#")) {
                    result.add(value);
                }
            }
        } catch (IOException failure) {
            warnings.add("读取 enabled.txt 失败: " + failure.getMessage());
            return null;
        }
        return result;
    }

    private Manifest readManifest(Path directory) {
        for (String relative : new String[]{
                "classes/META-INF/MANIFEST.MF",
                "META-INF/MANIFEST.MF"
        }) {
            Path file = directory.resolve(relative);
            if (Files.isRegularFile(file)) {
                try (InputStream input = Files.newInputStream(file)) {
                    return new Manifest(input);
                } catch (IOException failure) {
                    warnings.add("读取清单失败 " + file + ": " + failure.getMessage());
                }
            }
        }
        Path propertiesFile = directory.resolve("plugin.properties");
        if (Files.isRegularFile(propertiesFile)) {
            try (InputStream input = Files.newInputStream(propertiesFile)) {
                Properties properties = new Properties();
                properties.load(input);
                Manifest manifest = new Manifest();
                for (String key : properties.stringPropertyNames()) {
                    manifest.getMainAttributes().putValue(key, properties.getProperty(key));
                }
                return manifest;
            } catch (IOException failure) {
                warnings.add("读取 plugin.properties 失败 " + propertiesFile + ": " + failure.getMessage());
            }
        }
        return null;
    }

    public static Manifest readManifestFromZip(Path packageFile) {
        try (ZipFile zip = new ZipFile(packageFile.toFile())) {
            ZipEntry entry = zip.getEntry("classes/META-INF/MANIFEST.MF");
            if (entry == null) {
                entry = zip.getEntry("META-INF/MANIFEST.MF");
            }
            if (entry == null) {
                return null;
            }
            try (InputStream input = zip.getInputStream(entry)) {
                return new Manifest(input);
            }
        } catch (IOException failure) {
            return null;
        }
    }

    public static String value(Manifest manifest, String key) {
        if (manifest == null) {
            return null;
        }
        Attributes attributes = manifest.getMainAttributes();
        return attributes == null ? null : attributes.getValue(key);
    }

    private static String firstNonBlank(String first, String fallback) {
        return first == null || first.isBlank() ? fallback : first;
    }
}
