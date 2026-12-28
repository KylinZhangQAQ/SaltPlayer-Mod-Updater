import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import java.util.zip.*;

/** Packages build/classes + resources into a .spmod. */
public class Build {
    public static void main(String[] args) throws Exception {
        Path classes = Path.of(args.length > 0 ? args[0] : "build/classes");
        Path resources = Path.of(args.length > 1 ? args[1] : "src/main/resources");
        String version = args.length > 3 ? args[3].trim() : readVersion();
        if (!version.matches("\\d+(\\.\\d+){1,3}")) {
            throw new IllegalArgumentException("invalid version: " + version);
        }
        Path output = Path.of(args.length > 2 ? args[2]
                : "build/libs/plugin-dev.saltupdater-" + version + ".spmod");
        Path staging = Path.of("build/spmod");
        deleteRecursively(staging);
        Files.createDirectories(staging.resolve("classes"));
        Files.createDirectories(staging.resolve("META-INF"));
        Files.createDirectories(output.toAbsolutePath().getParent());

        copyTree(classes, staging.resolve("classes"));
        if (Files.isDirectory(resources)) {
            copyTree(resources, staging.resolve("classes"));
        }
        Manifest manifest = new Manifest();
        Attributes attributes = manifest.getMainAttributes();
        attributes.put(Attributes.Name.MANIFEST_VERSION, "1.0");
        attributes.putValue("Plugin-Class", "dev.saltupdater.MainPlugin");
        attributes.putValue("Plugin-Id", "dev.saltupdater");
        attributes.putValue("Plugin-Version", version);
        attributes.putValue("Plugin-Provider", "KylinZhangQAQ");
        attributes.putValue("Plugin-Name", "模组更新中心");
        attributes.putValue("Plugin-Description", "扫描本地模组、读取 GitHub 仓库并检查更新；支持 GitHub/Steam 插件市场、备份管理与进度提示");
        attributes.putValue("Plugin-Has-Config", "true");
        attributes.putValue("Plugin-Open-Source-Url", "https://github.com/KylinZhangQAQ/SaltPlayer-Mod-Updater");
        attributes.putValue("Plugin-Permissions", "key-bindings,class-transform");
        // Omit empty optional attributes: the host's manifest parser treats an
        // empty Plugin-Permissions value differently from a missing one.
        Path classesManifest = staging.resolve("classes/META-INF/MANIFEST.MF");
        Files.createDirectories(classesManifest.getParent());
        try (OutputStream out = Files.newOutputStream(classesManifest)) {
            manifest.write(out);
        }
        Manifest rootManifest = new Manifest();
        rootManifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        try (OutputStream out = Files.newOutputStream(staging.resolve("META-INF/MANIFEST.MF"))) {
            rootManifest.write(out);
        }

        List<Path> files;
        try (var stream = Files.walk(staging)) {
            files = stream.filter(Files::isRegularFile).sorted().toList();
        }
        try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(output)))) {
            zip.setLevel(Deflater.BEST_COMPRESSION);
            // Manifest first is conventional and helps tools that peek at the archive.
            addEntry(zip, staging, staging.resolve("META-INF/MANIFEST.MF"));
            addEntry(zip, staging, staging.resolve("classes/META-INF/MANIFEST.MF"));
            for (Path file : files) {
                if (file.equals(staging.resolve("META-INF/MANIFEST.MF"))
                        || file.equals(staging.resolve("classes/META-INF/MANIFEST.MF"))) {
                    continue;
                }
                addEntry(zip, staging, file);
            }
        }
        System.out.println("built " + output.toAbsolutePath() + " (" + Files.size(output) + " bytes)");
        try (ZipFile zip = new ZipFile(output.toFile())) {
            System.out.println("entries=" + zip.size());
            zip.stream().limit(12).forEach(entry -> System.out.println("  " + entry.getName()));
            List<String> forbidden = new ArrayList<>();
            zip.stream().forEach(entry -> {
                String n = entry.getName();
                if (n.startsWith("classes/androidx/compose/")
                        || n.startsWith("classes/org/jetbrains/skiko/")
                        || n.startsWith("classes/kotlin/")
                        || n.startsWith("classes/kotlinx/")
                        || n.endsWith(".dll")
                        || n.endsWith(".jar")) {
                    forbidden.add(n);
                }
            });
            if (!forbidden.isEmpty()) {
                throw new IllegalStateException("Forbidden host runtime bundled into .spmod ("
                        + forbidden.size() + " entries, first=" + forbidden.get(0) + ")");
            }
            System.out.println("blacklist-audit=PASS (0 forbidden Compose/Kotlin/Skiko/DLL/JAR entries)");
        }
    }

    private static String readVersion() throws IOException {
        Path file = Path.of("VERSION");
        if (Files.isRegularFile(file)) {
            String value = Files.readString(file).trim();
            if (!value.isEmpty()) {
                return value;
            }
        }
        return "0.0.0";
    }

    private static void addEntry(ZipOutputStream zip, Path root, Path file) throws IOException {
        String name = root.relativize(file).toString().replace('\\', '/');
        ZipEntry entry = new ZipEntry(name);
        entry.setTime(Files.getLastModifiedTime(file).toMillis());
        zip.putNextEntry(entry);
        Files.copy(file, zip);
        zip.closeEntry();
    }

    private static void copyTree(Path source, Path target) throws IOException {
        if (!Files.isDirectory(source)) {
            throw new IOException("missing directory: " + source);
        }
        try (var stream = Files.walk(source)) {
            for (Path path : stream.toList()) {
                Path destination = target.resolve(source.relativize(path).toString());
                if (Files.isDirectory(path)) {
                    Files.createDirectories(destination);
                } else {
                    Files.createDirectories(destination.getParent());
                    Files.copy(path, destination, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static void deleteRecursively(Path path) throws IOException {
        if (!Files.exists(path)) {
            return;
        }
        try (var stream = Files.walk(path)) {
            for (Path item : stream.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(item);
            }
        }
    }
}


