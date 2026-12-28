package dev.saltupdater.ui;

import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Enumerates fonts visible to the current user.
 *
 * <p>Java on Windows does not consistently enumerate fonts installed only for
 * the current user (the files live in LOCALAPPDATA and are registered under
 * HKCU). Scan and register those files, then merge families from the system
 * font environment. Families are deduplicated case-insensitively so a font
 * installed both per-user and for all users appears once.</p>
 */
public final class FontCatalog {
    private static final Object LOCK = new Object();
    private static final Set<String> REGISTERED_FILES = new LinkedHashSet<>();
    private static final Map<String, String> USER_FAMILIES = new LinkedHashMap<>();
    private static final Map<String, String> REGISTERED_FAMILIES = new LinkedHashMap<>();
    private static volatile Map<String, Path> systemFontFiles;

    private FontCatalog() {
    }

    /**
     * Resolves a font family name to a local .ttf/.otf file path if available
     * in per-user or Windows Fonts directories (for Compose Desktop font loading).
     */
    public static Path findFontFile(String familyName) {
        if (familyName == null || familyName.isBlank()) {
            return null;
        }
        String target = familyName.trim();
        registerUserFonts();
        synchronized (LOCK) {
            for (Map.Entry<String, String> e : USER_FAMILIES.entrySet()) {
                if (target.equalsIgnoreCase(e.getValue())) {
                    Path p = Path.of(e.getKey());
                    if (Files.isRegularFile(p) && isComposeSupportedFont(p)) {
                        return p;
                    }
                }
            }
        }
        Map<String, Path> sys = ensureSystemFontFiles();
        Path exact = sys.get(target.toLowerCase(Locale.ROOT));
        if (exact != null && Files.isRegularFile(exact)) {
            return exact;
        }
        return null;
    }

    private static boolean isComposeSupportedFont(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".ttf") || name.endsWith(".otf");
    }

    private static Map<String, Path> ensureSystemFontFiles() {
        Map<String, Path> cached = systemFontFiles;
        if (cached != null) return cached;
        Map<String, Path> map = new LinkedHashMap<>();
        String winDir = System.getenv("WINDIR");
        if (winDir == null || winDir.isBlank()) winDir = "C:\\Windows";
        Path fontsDir = Path.of(winDir, "Fonts");
        if (Files.isDirectory(fontsDir)) {
            try (var stream = Files.list(fontsDir)) {
                for (Path p : stream.filter(Files::isRegularFile).filter(FontCatalog::isComposeSupportedFont).toList()) {
                    try {
                        Font f = Font.createFont(Font.TRUETYPE_FONT, p.toFile());
                        String fam = f.getFamily();
                        if (fam != null && !fam.isBlank()) {
                            map.putIfAbsent(fam.toLowerCase(Locale.ROOT), p);
                        }
                        String name = f.getFontName();
                        if (name != null && !name.isBlank()) {
                            map.putIfAbsent(name.toLowerCase(Locale.ROOT), p);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        systemFontFiles = map;
        return map;
    }

    public static List<String> familyNames() {
        registerUserFonts();
        Map<String, String> families = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (String family : GraphicsEnvironment.getLocalGraphicsEnvironment()
                .getAvailableFontFamilyNames()) {
            if (family != null && !family.isBlank()) {
                families.putIfAbsent(family, family);
            }
        }
        synchronized (LOCK) {
            for (String family : USER_FAMILIES.values()) {
                if (family != null && !family.isBlank()) {
                    families.putIfAbsent(family, family);
                }
            }
        }
        return new ArrayList<>(families.values());
    }

    /** Registers fonts from the per-user Windows font directory with Java. */
    public static void registerUserFonts() {
        String localAppData = System.getenv("LOCALAPPDATA");
        if (localAppData == null || localAppData.isBlank()) {
            return;
        }
        Path directory = Path.of(localAppData, "Microsoft", "Windows", "Fonts");
        if (!Files.isDirectory(directory)) {
            return;
        }
        List<Path> files;
        try (var stream = Files.list(directory)) {
            files = stream.filter(Files::isRegularFile)
                    .filter(FontCatalog::isFontFile)
                    .toList();
        } catch (Exception failure) {
            return;
        }
        synchronized (LOCK) {
            USER_FAMILIES.clear();
            for (Path file : files) {
                String key = file.toAbsolutePath().normalize().toString();
                if (REGISTERED_FILES.contains(key)) {
                    String cached = REGISTERED_FAMILIES.get(key);
                    if (cached != null) {
                        USER_FAMILIES.put(key, cached);
                    }
                    continue;
                }
                try {
                    if (key.toLowerCase(Locale.ROOT).endsWith(".ttc")) {
                        for (Font font : Font.createFonts(file.toFile())) {
                            register(font, key);
                        }
                    } else {
                        register(Font.createFont(Font.TRUETYPE_FONT, file.toFile()), key);
                    }
                    REGISTERED_FILES.add(key);
                } catch (Exception ignored) {
                    // Some font formats are not supported by the bundled JRE.
                }
            }
        }
    }

    private static void register(Font font, String fileKey) {
        if (font == null) {
            return;
        }
        String family = font.getFamily();
        if (family != null && !family.isBlank()) {
            USER_FAMILIES.put(fileKey, family);
            REGISTERED_FAMILIES.put(fileKey, family);
        }
        try {
            GraphicsEnvironment.getLocalGraphicsEnvironment().registerFont(font);
        } catch (IllegalArgumentException ignored) {
            // Already registered by the system or by another user font file.
        }
    }

    private static boolean isFontFile(Path file) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".ttf") || name.endsWith(".otf") || name.endsWith(".ttc");
    }
}
