import com.xuncorp.spw.workshop.api.Channel;
import com.xuncorp.spw.workshop.api.PluginContext;
import dev.saltupdater.core.AppPaths;
import dev.saltupdater.core.InstallService;
import dev.saltupdater.core.Json;
import dev.saltupdater.core.Settings;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Exercises the generated install.ps1 helper without needing a real file lock. */
public class DeferredTest {
    public static void main(String[] args) throws Exception {
        Path root = Path.of("build/deferred").toAbsolutePath().normalize();
        delete(root);
        Path plugins = root.resolve("plugins");
        Path oldDir = plugins.resolve("test-1.0.0");
        Files.createDirectories(oldDir.resolve("classes/META-INF"));
        Files.writeString(oldDir.resolve("classes/META-INF/MANIFEST.MF"),
                manifest("test.plugin", "1.0.0"), StandardCharsets.UTF_8);
        makePackage(plugins.resolve("test-1.0.0.spmod"), "test.plugin", "1.0.0");
        Path newPackage = root.resolve("test-1.2.0.spmod");
        makePackage(newPackage, "test.plugin", "1.2.0");

        System.setProperty("spw.updater.pluginsRoot", plugins.toString());
        System.setProperty("spw.updater.dataDir", root.resolve("data").toString());
        PluginContext context = new PluginContext("dev.saltupdater", "1.0.0",
                oldDir.toString(), "1.19.0", Channel.MS);
        AppPaths paths = AppPaths.create(context);
        Settings settings = new Settings();
        InstallService service = new InstallService(paths, settings);
        Method write = InstallService.class.getDeclaredMethod("writeInstallScript");
        write.setAccessible(true);
        write.invoke(service);

        String id = "test-job-1";
        Path jobDir = paths.jobsDir.resolve(id);
        Files.createDirectories(jobDir);
        Path staged = jobDir.resolve("package.spmod");
        Files.copy(newPackage, staged);
        Path jobFile = jobDir.resolve("job.json");
        String job = Json.write(Json.object(
                "id", id,
                "pluginId", "test.plugin",
                "pluginName", "Test Plugin",
                "oldVersion", "1.0.0",
                "newVersion", "1.2.0",
                "pluginsRoot", plugins.toString(),
                "backupsDir", paths.backupsDir.toString(),
                "oldDirName", "test-1.0.0",
                "oldPackageName", "test-1.0.0.spmod",
                "newDirName", "test-1.2.0",
                "newPackageName", "test-1.2.0.spmod",
                "packagePath", staged.toString(),
                "pid", 0,
                "appCommand", "",
                "packageFamily", "",
                "restart", false,
                "createdAt", System.currentTimeMillis()
        ));
        Files.writeString(jobFile, job, StandardCharsets.UTF_8);

        Process process = new ProcessBuilder("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass",
                "-File", paths.installScript.toString(), "-JobFile", jobFile.toString())
                .redirectErrorStream(true)
                .start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit = process.waitFor();
        System.out.println("helper exit=" + exit + " output=" + output);
        System.out.println("new dir=" + Files.isDirectory(plugins.resolve("test-1.2.0")));
        System.out.println("new pkg=" + Files.isRegularFile(plugins.resolve("test-1.2.0.spmod")));
        System.out.println("old dir=" + Files.exists(plugins.resolve("test-1.0.0")));
        Path result = paths.updatesDir.resolve("install-result-" + id + ".json");
        System.out.println("result exists=" + Files.isRegularFile(result));
        if (Files.isRegularFile(result)) {
            System.out.println(Files.readString(result, StandardCharsets.UTF_8));
        }
        Path log = paths.updatesDir.resolve("install.log");
        if (Files.isRegularFile(log)) {
            System.out.println("--- install.log ---");
            System.out.println(Files.readString(log, StandardCharsets.UTF_8));
        }
    }

    private static String manifest(String id, String version) {
        return "Manifest-Version: 1.0\nPlugin-Class: example.Main\nPlugin-Id: " + id
                + "\nPlugin-Version: " + version + "\nPlugin-Name: Test\n\n";
    }

    private static void makePackage(Path file, String id, String version) throws Exception {
        Files.createDirectories(file.toAbsolutePath().getParent());
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            Manifest root = new Manifest();
            root.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
            zip.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            root.write(zip);
            zip.closeEntry();
            Manifest full = new Manifest();
            full.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
            full.getMainAttributes().putValue("Plugin-Class", "example.Main");
            full.getMainAttributes().putValue("Plugin-Id", id);
            full.getMainAttributes().putValue("Plugin-Version", version);
            full.getMainAttributes().putValue("Plugin-Name", "Test");
            zip.putNextEntry(new ZipEntry("classes/META-INF/MANIFEST.MF"));
            full.write(zip);
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("classes/Test.class"));
            zip.write(new byte[]{1, 2, 3});
            zip.closeEntry();
        }
    }

    private static void delete(Path root) throws Exception {
        if (!Files.exists(root)) {
            return;
        }
        try (var stream = Files.walk(root)) {
            for (Path path : stream.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}
