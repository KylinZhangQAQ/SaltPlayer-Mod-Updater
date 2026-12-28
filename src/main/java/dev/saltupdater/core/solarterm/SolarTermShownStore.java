package dev.saltupdater.core.solarterm;

import dev.saltupdater.core.Json;
import dev.saltupdater.core.Log;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe persistent store tracking which solar terms have already been
 * auto-shown per calendar year, keyed by {@code solarTermId:year}
 * (e.g. {@code lichun:2026}), stored independently from {@code festival-shown.json}.
 */
public final class SolarTermShownStore {
    private final Path file;
    private final Object ioLock = new Object();
    private final Set<String> shownKeys = ConcurrentHashMap.newKeySet();

    public SolarTermShownStore(Path file) {
        this.file = file;
        load();
    }

    public boolean hasShown(String solarTermId, int year) {
        if (solarTermId == null || solarTermId.isBlank()) return false;
        return shownKeys.contains(solarTermId + ":" + year);
    }

    public void markShown(String solarTermId, int year) {
        if (solarTermId == null || solarTermId.isBlank()) return;
        String key = solarTermId + ":" + year;
        if (shownKeys.add(key)) {
            save();
        }
    }

    public Set<String> snapshotKeys() {
        return Set.copyOf(shownKeys);
    }

    private void load() {
        if (file == null || !Files.isRegularFile(file)) return;
        synchronized (ioLock) {
            try {
                String raw = Files.readString(file, StandardCharsets.UTF_8);
                Map<String, Object> root = Json.parseObject(raw);
                for (Object item : Json.list(root.get("shown"))) {
                    String s = Json.string(item, "").trim();
                    if (!s.isEmpty()) {
                        shownKeys.add(s);
                    }
                }
            } catch (Throwable ex) {
                Log.warn("读取节气展示记录失败，将从空记录继续: " + ex.getMessage());
            }
        }
    }

    private void save() {
        if (file == null) return;
        synchronized (ioLock) {
            try {
                if (file.getParent() != null) {
                    Files.createDirectories(file.getParent());
                }
                Map<String, Object> root = new LinkedHashMap<>();
                root.put("version", 1);
                root.put("shown", shownKeys.stream().sorted().toList());
                String json = Json.write(root);
                Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
                Files.writeString(tmp, json, StandardCharsets.UTF_8);
                try {
                    Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (Throwable ignored) {
                    Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (Throwable ex) {
                Log.warn("保存节气展示记录失败: " + ex.getMessage());
            }
        }
    }
}
