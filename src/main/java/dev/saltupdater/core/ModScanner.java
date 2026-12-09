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
    private final AppPaths paths;
    private final List<String> warnings = new ArrayList<>();

    public ModScanner(AppPaths paths) {
        this.paths = paths;
    }

    public List<String> warnings() {
        return List.copyOf(warnings);
    }

    public List<ModInfo> scan() {
        warnings.clear();
        List<ModInfo> result = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        if (!Files.isDirectory(paths.pluginsRoot)) {
            warnings.add("模组目录不存在: " + paths.pluginsRoot);
            return result;
        }
        Set<String> enabled = readEnabledIds();
        Map<String, Path> packageIndex = new HashMap<>();
        List<Path> packageFiles = listPackages();
        for (Path packageFile : packageFiles) {
            Manifest manifest = readManifestFromZip(packageFile);
            String id = value(manifest, "Plugin-Id");
            if (id != null && !id.isBlank()) {
                packageIndex.put(id, packageFile);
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
                Path packageFile = paths.pluginsRoot.resolve(directory.getFileName() + ".spmod");
                if (!Files.isRegularFile(packageFile)) {
                    packageFile = packageIndex.get(id);
                }
                ModInfo info = new ModInfo(
                        id,
                        firstNonBlank(value(manifest, "Plugin-Name"), id),
                        version,
                        firstNonBlank(value(manifest, "Plugin-Provider"), ""),
                        firstNonBlank(value(manifest, "Plugin-Description"), ""),
                        firstNonBlank(value(manifest, "Plugin-Open-Source-Url"), ""),
                        directory.getFileName().toString(),
                        directory,
                        packageFile,
                        enabled == null || enabled.contains(id),
                        false
                );
                if (seenIds.add(id)) {
                    result.add(info);
                }
            }
        } catch (IOException failure) {
            warnings.add("扫描模组目录失败: " + failure.getMessage());
            Log.error("扫描模组目录失败", failure);
        }

        // Packages without an extracted directory are still shown so the user
        // can install them, but they cannot be loaded by SPW in that state.
        for (Path packageFile : packageFiles) {
            Manifest manifest = readManifestFromZip(packageFile);
            String id = value(manifest, "Plugin-Id");
            String version = value(manifest, "Plugin-Version");
            if (id == null || id.isBlank() || version == null || version.isBlank() || !seenIds.add(id)) {
                continue;
            }
            String base = packageFile.getFileName().toString();
            if (base.toLowerCase(Locale.ROOT).endsWith(".spmod")) {
                base = base.substring(0, base.length() - ".spmod".length());
            }
            result.add(new ModInfo(
                    id,
                    firstNonBlank(value(manifest, "Plugin-Name"), id),
                    version,
                    firstNonBlank(value(manifest, "Plugin-Provider"), ""),
                    firstNonBlank(value(manifest, "Plugin-Description"), ""),
                    firstNonBlank(value(manifest, "Plugin-Open-Source-Url"), ""),
                    base,
                    null,
                    packageFile,
                    enabled == null || enabled.contains(id),
                    true
            ));
        }

        result.sort(Comparator.comparing(mod -> mod.displayName().toLowerCase(Locale.ROOT)));
        return result;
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
