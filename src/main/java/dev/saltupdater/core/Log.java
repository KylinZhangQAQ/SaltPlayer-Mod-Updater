package dev.saltupdater.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/** Small rotating file logger.  Never throws into plugin code. */
public final class Log {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");
    private static final Object LOCK = new Object();
    private static volatile Path file;

    private Log() {
    }

    public static void init(Path logFile) {
        file = logFile;
        try {
            if (logFile != null && Files.exists(logFile) && Files.size(logFile) > 2L * 1024 * 1024) {
                Path old = logFile.resolveSibling(logFile.getFileName() + ".1");
                Files.move(logFile, old, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            if (logFile != null && logFile.getParent() != null) {
                Files.createDirectories(logFile.getParent());
            }
        } catch (IOException ignored) {
            // Logging must not break the plugin.
        }
    }

    public static Path file() {
        return file;
    }

    public static void info(String message) {
        write("INFO", message, null);
    }

    public static void warn(String message) {
        write("WARN", message, null);
    }

    public static void error(String message, Throwable failure) {
        write("ERROR", message, failure);
    }

    private static void write(String level, String message, Throwable failure) {
        String line = "[" + LocalDateTime.now().format(TIME) + "] [" + level + "] ["
                + Thread.currentThread().getName() + "] " + message;
        if (failure != null) {
            line += "\n" + stackTrace(failure);
        }
        synchronized (LOCK) {
            System.out.println(line);
            Path target = file;
            if (target != null) {
                try {
                    Files.writeString(target, line + System.lineSeparator(), StandardCharsets.UTF_8,
                            StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                } catch (IOException ignored) {
                    // Ignore.
                }
            }
        }
    }

    public static String stackTrace(Throwable failure) {
        java.io.StringWriter writer = new java.io.StringWriter();
        failure.printStackTrace(new java.io.PrintWriter(writer));
        return writer.toString();
    }
}
