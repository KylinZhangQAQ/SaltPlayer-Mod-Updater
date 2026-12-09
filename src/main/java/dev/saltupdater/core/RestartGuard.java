package dev.saltupdater.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Limits automatic restarts in a short window so the host's crash detector
 * does not mistake several quick updates for repeated crashes.
 */
public final class RestartGuard {
    static final long WINDOW_MILLIS = 10L * 60L * 1000L;
    static final int MAX_RESTARTS = 2;
    private static final Object LOCK = new Object();

    private RestartGuard() {
    }

    /** Records one automatic restart if the recent budget still permits it. */
    public static boolean allow(Path historyFile) {
        synchronized (LOCK) {
            long now = System.currentTimeMillis();
            List<Long> recent = recent(historyFile, now);
            if (recent.size() >= MAX_RESTARTS) {
                Log.warn("自动重启已暂停：10 分钟内已自动重启 " + recent.size() + " 次，避免触发宿主安全模式");
                prune(historyFile, recent);
                return false;
            }
            recent.add(now);
            try {
                Files.createDirectories(historyFile.toAbsolutePath().getParent());
                StringBuilder text = new StringBuilder();
                for (Long stamp : recent) {
                    text.append(stamp).append('\n');
                }
                Files.writeString(historyFile, text.toString(), StandardCharsets.UTF_8);
            } catch (IOException failure) {
                Log.warn("记录重启历史失败: " + failure.getMessage());
            }
            return true;
        }
    }

    public static int recentCount(Path historyFile) {
        return recent(historyFile, System.currentTimeMillis()).size();
    }

    private static List<Long> recent(Path historyFile, long now) {
        List<Long> result = new ArrayList<>();
        if (historyFile == null || !Files.isRegularFile(historyFile)) {
            return result;
        }
        try {
            for (String line : Files.readAllLines(historyFile, StandardCharsets.UTF_8)) {
                try {
                    long stamp = Long.parseLong(line.trim());
                    if (now - stamp >= 0 && now - stamp < WINDOW_MILLIS) {
                        result.add(stamp);
                    }
                } catch (NumberFormatException ignored) {
                    // Ignore malformed lines.
                }
            }
        } catch (IOException failure) {
            Log.warn("读取重启历史失败: " + failure.getMessage());
        }
        return result;
    }

    private static void prune(Path historyFile, List<Long> recent) {
        try {
            StringBuilder text = new StringBuilder();
            for (Long stamp : recent) {
                text.append(stamp).append('\n');
            }
            Files.writeString(historyFile, text.toString(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // Best effort.
        }
    }
}
