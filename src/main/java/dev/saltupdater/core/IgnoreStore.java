package dev.saltupdater.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;

/** Persistent per-plugin update-ignore rules. */
public final class IgnoreStore {
    public record Rule(String version, boolean permanent) {
    }

    private final Path file;
    private final Map<String, Rule> rules = new LinkedHashMap<>();

    private IgnoreStore(Path file) {
        this.file = file;
    }

    public static IgnoreStore load(Path file) {
        IgnoreStore store = new IgnoreStore(file);
        if (file == null || !Files.isRegularFile(file)) {
            return store;
        }
        try {
            Map<String, Object> root = Json.parseObject(Files.readString(file, StandardCharsets.UTF_8));
            for (Map.Entry<String, Object> entry : root.entrySet()) {
                Map<String, Object> value = Json.map(entry.getValue());
                store.rules.put(entry.getKey(), new Rule(
                        Json.string(value.get("version"), ""),
                        Json.bool(value.get("permanent"), false)));
            }
        } catch (Exception failure) {
            Log.warn("忽略更新配置无法读取，已忽略: " + failure.getMessage());
        }
        return store;
    }

    public synchronized boolean ignored(String pluginId, String latestVersion) {
        Rule rule = rules.get(pluginId);
        if (rule == null) {
            return false;
        }
        if (rule.permanent()) {
            return true;
        }
        if (rule.version() == null || rule.version().isBlank()
                || latestVersion == null || latestVersion.isBlank()) {
            return false;
        }
        Version ignored = Version.parse(rule.version());
        Version latest = Version.parse(latestVersion);
        if (ignored == null || latest == null) {
            return rule.version().equalsIgnoreCase(latestVersion);
        }
        return latest.compareTo(ignored) <= 0;
    }

    public synchronized Rule rule(String pluginId) {
        return rules.get(pluginId);
    }

    public synchronized void ignoreVersion(String pluginId, String version) {
        rules.put(pluginId, new Rule(version == null ? "" : version, false));
        save();
    }

    public synchronized void ignorePermanently(String pluginId) {
        Rule old = rules.get(pluginId);
        rules.put(pluginId, new Rule(old == null ? "" : old.version(), true));
        save();
    }

    public synchronized void clear(String pluginId) {
        rules.remove(pluginId);
        save();
    }

    private void save() {
        try {
            Files.createDirectories(file.getParent());
            Map<String, Object> root = new LinkedHashMap<>();
            for (Map.Entry<String, Rule> entry : rules.entrySet()) {
                root.put(entry.getKey(), Json.object(
                        "version", entry.getValue().version(),
                        "permanent", entry.getValue().permanent()));
            }
            Path temp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(temp, Json.write(root), StandardCharsets.UTF_8);
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFailure) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException failure) {
            Log.warn("保存忽略更新配置失败: " + failure.getMessage());
        }
    }
}
