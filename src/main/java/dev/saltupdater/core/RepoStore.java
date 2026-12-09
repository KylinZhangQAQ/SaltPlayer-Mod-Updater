package dev.saltupdater.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Maps plugin IDs to GitHub repositories, including user-supplied overrides. */
public final class RepoStore {
    public record GitHubRepo(String owner, String name) {
        public String htmlUrl() {
            return "https://github.com/" + owner + "/" + name;
        }

        public String apiUrl() {
            return "https://api.github.com/repos/" + owner + "/" + name;
        }

        public String slug() {
            return owner + "/" + name;
        }
    }

    private static final Pattern OWNER_REPO = Pattern.compile("^([A-Za-z0-9_.-]{1,100})/([A-Za-z0-9_.-]{1,100})$");
    private static final Pattern SSH = Pattern.compile("^git@github\\.com:([^/]+)/(.+?)(?:\\.git)?$");

    private final Path file;
    private final Map<String, String> overrides = new LinkedHashMap<>();

    public RepoStore(Path file) {
        this.file = file;
    }

    public synchronized void load() {
        overrides.clear();
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        try {
            Object root = Json.parse(Files.readString(file, StandardCharsets.UTF_8));
            for (Map.Entry<String, Object> entry : Json.map(root).entrySet()) {
                String value = Json.string(entry.getValue(), "").trim();
                if (!value.isEmpty()) {
                    overrides.put(entry.getKey(), value);
                }
            }
        } catch (Exception failure) {
            Log.warn("读取仓库映射失败: " + failure);
        }
    }

    public synchronized void save() {
        if (file == null) {
            return;
        }
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, Json.write(overrides), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            Log.error("保存仓库映射失败", failure);
        }
    }

    public synchronized String override(String pluginId) {
        return overrides.getOrDefault(pluginId, "");
    }

    public synchronized void put(String pluginId, String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            overrides.remove(pluginId);
        } else {
            overrides.put(pluginId, rawUrl.trim());
        }
        save();
    }

    public static GitHubRepo normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        Matcher ssh = SSH.matcher(value);
        if (ssh.matches()) {
            return build(ssh.group(1), ssh.group(2));
        }
        if (value.startsWith("github.com/")) {
            value = "https://" + value;
        }
        if (value.startsWith("www.github.com/")) {
            value = "https://" + value;
        }
        if (value.startsWith("http://") || value.startsWith("https://")) {
            String rest = value.substring(value.indexOf("://") + 3);
            int slash = rest.indexOf('/');
            if (slash < 0) {
                return null;
            }
            String host = rest.substring(0, slash).toLowerCase(Locale.ROOT);
            if (host.startsWith("www.")) {
                host = host.substring(4);
            }
            if (!host.equals("github.com")) {
                return null;
            }
            String path = rest.substring(slash + 1);
            int query = path.indexOf('?');
            if (query >= 0) {
                path = path.substring(0, query);
            }
            int hash = path.indexOf('#');
            if (hash >= 0) {
                path = path.substring(0, hash);
            }
            if (path.endsWith(".git")) {
                path = path.substring(0, path.length() - 4);
            }
            String[] pieces = path.split("/");
            if (pieces.length < 2) {
                return null;
            }
            return build(pieces[0], pieces[1]);
        }
        Matcher matcher = OWNER_REPO.matcher(value);
        if (matcher.matches()) {
            return build(matcher.group(1), matcher.group(2));
        }
        return null;
    }

    private static GitHubRepo build(String owner, String name) {
        String cleanName = name;
        if (cleanName.endsWith(".git")) {
            cleanName = cleanName.substring(0, cleanName.length() - 4);
        }
        if (!owner.matches("[A-Za-z0-9_.-]{1,100}") || !cleanName.matches("[A-Za-z0-9_.-]{1,100}")) {
            return null;
        }
        return new GitHubRepo(owner, cleanName);
    }
}
