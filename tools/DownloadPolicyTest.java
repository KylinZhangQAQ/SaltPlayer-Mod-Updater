import com.xuncorp.spw.workshop.api.Channel;
import com.xuncorp.spw.workshop.api.PluginContext;
import dev.saltupdater.core.*;
import java.nio.file.*;
import java.lang.reflect.*;
import java.util.List;

public class DownloadPolicyTest {
    public static void main(String[] args) throws Exception {
        Path root = Path.of("build/policy-test").toAbsolutePath().normalize();
        delete(root);
        Path plugins = root.resolve("plugins");
        Path self = plugins.resolve("plugin-dev.saltupdater-1.0.0");
        Files.createDirectories(self.resolve("classes/META-INF"));
        System.setProperty("spw.updater.pluginsRoot", plugins.toString());
        System.setProperty("spw.updater.dataDir", root.resolve("data").toString());
        String version = Files.readString(Path.of("VERSION")).trim();
        Path packageFile = Path.of("build/libs/plugin-dev.saltupdater-" + version + ".spmod");
        if (!Files.isRegularFile(packageFile)) throw new AssertionError("missing build package: " + packageFile);
        PluginContext context = new PluginContext("dev.saltupdater", version, self.toString(), "1.19.0", Channel.MS);
        AppPaths paths = AppPaths.create(context);
        Path downloaded = paths.downloadsDir.resolve(packageFile.getFileName().toString());
        Files.copy(packageFile, downloaded, StandardCopyOption.REPLACE_EXISTING);
        Settings settings = new Settings();
        UpdateService service = new UpdateService(paths, settings, new RepoStore(paths.repoFile));
        ModInfo mod = new ModInfo("dev.saltupdater", "Plugin Updater", version, "Tester", "", "",
                "plugin-dev.saltupdater-1.0.0", self, null, true, false);
        ModRow row = new ModRow(mod);
        AssetInfo asset = new AssetInfo(packageFile.getFileName().toString(), "https://example.invalid/" + packageFile.getFileName(),
                Files.size(packageFile), "application/octet-stream", "");
        row.release = new ReleaseInfo("v" + version, "v" + version, "", "", false, "",
                Version.parse(version), List.of(asset));
        row.status = ModRow.Status.DOWNLOADED;
        row.downloaded = downloaded;
        if (!Files.isRegularFile(row.downloaded)) throw new AssertionError("download path missing");
        System.out.println("REUSE_SETUP_OK status=" + row.status + " file=" + row.downloaded.getFileName());

        // A non-self package must still install directly and clean its source package.
        Path testZip = root.resolve("test-plugin.zip");
        createPluginZip(testZip, "dev.test", "Test Plugin", "2.0.0");
        Path testDownload = paths.downloadsDir.resolve("dev.test-2.0.0.spmod");
        Files.copy(testZip, testDownload, StandardCopyOption.REPLACE_EXISTING);
        ModInfo testMod = new ModInfo("dev.test", "Test Plugin", "1.0.0", "Tester", "", "",
                "dev.test-1.0.0", null, null, true, false);
        ModRow testRow = new ModRow(testMod);
        testRow.release = new ReleaseInfo("v2.0.0", "v2.0.0", "", "", false, "",
                Version.parse("2.0.0"), List.of(new AssetInfo("dev.test-2.0.0.spmod",
                "https://example.invalid/" + testZip.getFileName(), Files.size(testZip), "application/octet-stream", "")));
        testRow.downloaded = testDownload;
        Method install = UpdateService.class.getDeclaredMethod("installInternal", ModRow.class, UpdateService.Listener.class);
        install.setAccessible(true);
        try {
            install.invoke(service, testRow, new UpdateService.Listener() {});
        } catch (InvocationTargetException ignored) {
            // Host toast is unavailable in this harness.
        }
        if (Files.exists(testDownload)) throw new AssertionError("download not cleaned: " + testDownload);
        if (testRow.status != ModRow.Status.INSTALLED) throw new AssertionError("not installed: " + testRow.status + " " + testRow.message);
        System.out.println("CLEANUP_OK status=" + testRow.status + " downloaded_exists=" + Files.exists(testDownload));

        Path bad = paths.downloadsDir.resolve("failed-package.spmod");
        Files.writeString(bad, "not a zip");
        ModRow failed = new ModRow(testMod);
        failed.release = testRow.release;
        failed.downloaded = bad;
        try {
            install.invoke(service, failed, new UpdateService.Listener() {});
        } catch (InvocationTargetException ignored) {
        }
        if (!Files.isRegularFile(bad)) throw new AssertionError("failed download was deleted");
        if (failed.status != ModRow.Status.ERROR) throw new AssertionError("failure status=" + failed.status);
        System.out.println("FAIL_RETAIN_OK status=" + failed.status + " file_exists=" + Files.isRegularFile(bad));
        service.close();
    }

    static void createPluginZip(Path file, String id, String name, String version) throws Exception {
        try (var zip = new java.util.zip.ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new java.util.zip.ZipEntry("classes/META-INF/MANIFEST.MF"));
            String manifest = "Manifest-Version: 1.0\r\nPlugin-Id: " + id
                    + "\r\nPlugin-Version: " + version + "\r\nPlugin-Name: " + name + "\r\n\r\n";
            zip.write(manifest.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new java.util.zip.ZipEntry("classes/Test.class"));
            zip.write(new byte[]{1, 2, 3});
            zip.closeEntry();
        }
    }

    static void delete(Path p) throws Exception {
        if (!Files.exists(p)) return;
        try (var s = Files.walk(p)) {
            for (Path x : s.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(x);
        }
    }
}
