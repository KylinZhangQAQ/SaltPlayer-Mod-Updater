import com.xuncorp.spw.workshop.api.Channel;
import com.xuncorp.spw.workshop.api.PluginContext;
import dev.saltupdater.core.AppPaths;
import dev.saltupdater.core.AssetInfo;
import dev.saltupdater.core.Downloader;
import dev.saltupdater.core.GitHubClient;
import dev.saltupdater.core.InstallService;
import dev.saltupdater.core.Json;
import dev.saltupdater.core.ModInfo;
import dev.saltupdater.core.ModRow;
import dev.saltupdater.core.ModScanner;
import dev.saltupdater.core.PackageValidator;
import dev.saltupdater.core.ReleaseInfo;
import dev.saltupdater.core.RepoStore;
import dev.saltupdater.core.Settings;
import dev.saltupdater.core.UpdateError;
import dev.saltupdater.core.Version;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Dependency-free smoke tests for the update core. */
public class SelfTest {
    private static int passed;
    private static int failed;

    public static void main(String[] args) throws Exception {
        testVersions();
        testReleaseSelection();
        testJson();
        testRepoNormalize();
        Path root = Path.of("build/selftest").toAbsolutePath().normalize();
        delete(root);
        testScanner(root.resolve("scan"));
        testValidator(root.resolve("package"));
        testInstall(root.resolve("install"));
        testBackupControls(root.resolve("backup"));
        testMarketInstall(root.resolve("market"));
        System.out.println();
        System.out.println("passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void testVersions() {
        eq("v1.2.3 > 1.2.2", true, Version.parse("v1.2.3").compareTo(Version.parse("1.2.2")) > 0);
        eq("prerelease < release", true, Version.parse("1.2.3-beta.1").compareTo(Version.parse("1.2.3")) < 0);
        eq("build metadata ignored", 0, Version.parse("1.2.3+abc").compareTo(Version.parse("1.2.3")));
        eq("release prefix", true, Version.parse("release/1.2.3") != null);
        eq("four parts", true, Version.parse("1.2.3.4").compareTo(Version.parse("1.2.3")) > 0);
        eq("invalid", null, Version.parse("nightly"));
        eq("beta2 > beta1", true, Version.parse("1.2.3-beta.2").compareTo(Version.parse("1.2.3-beta.1")) > 0);
        eq("numeric prerelease < alpha", true, Version.parse("1.0.0-1").compareTo(Version.parse("1.0.0-alpha")) < 0);
        eq("prefixed tag", "0.1.0", Version.parseTag("SPW-Track-Control_v0.1.0").display());
        eq("hyphen prefixed tag", "0.1.0", Version.parseTag("SPW-Track-Control-v0.1.0").display());
        eq("prefixed prerelease tag", "1.2.3-beta.1", Version.parseTag("name-v1.2.3-beta.1").display());
        eq("plain tag", "1.2.3", Version.parseTag("v1.2.3").display());
        eq("invalid tag", null, Version.parseTag("nightly"));
    }

    private static void testReleaseSelection() {
        ReleaseInfo oldHighVersion = new ReleaseInfo("v1.10", "", "", "", false,
                "2026-11-01T13:17:05Z", Version.parse("1.10"), List.of());
        ReleaseInfo newerLowVersion = new ReleaseInfo("v1.5.0", "", "", "", false,
                "2026-11-07T11:54:43Z", Version.parse("1.5.0"), List.of());
        eq("published newer wins", "v1.5.0", GitHubClient.newestByPublished(
                List.of(oldHighVersion, newerLowVersion)).tag());
        eq("published newer wins reversed", "v1.5.0", GitHubClient.newestByPublished(
                List.of(newerLowVersion, oldHighVersion)).tag());
    }

    private static void testJson() {
        String source = "{\"a\":[1,true,null,\"x\\n\\u4e2d\"],\"b\":{\"c\":2.5}}";
        Object value = Json.parse(source);
        eq("json number", 1L, Json.get(value, "a", "0"));
        eq("json string", "x\n中", Json.get(value, "a", "3"));
        eq("json decimal", 2.5, Json.get(value, "b", "c"));
        String encoded = Json.write(value);
        eq("json roundtrip", true, Json.parse(encoded) instanceof Map<?, ?>);
    }

    private static void testRepoNormalize() {
        eq("repo html", "GaBoron/SPW-Lyrics", RepoStore.normalize("https://github.com/GaBoron/SPW-Lyrics").slug());
        eq("repo releases", "GaBoron/SPW-Lyrics",
                RepoStore.normalize("https://github.com/GaBoron/SPW-Lyrics/releases/tag/v1.0").slug());
        eq("repo ssh", "owner/repo", RepoStore.normalize("git@github.com:owner/repo.git").slug());
        eq("repo short", "owner/repo", RepoStore.normalize("owner/repo").slug());
        eq("repo invalid", null, RepoStore.normalize("https://gitlab.com/owner/repo"));
    }

    private static void testScanner(Path root) throws Exception {
        Path plugins = root.resolve("plugins");
        makePlugin(plugins, "alpha-1.0.0", "test.alpha", "1.0.0", "Alpha", "https://github.com/owner/alpha");
        makePlugin(plugins, "beta-2.0.0", "test.beta", "2.0.0", "Beta", "");
        Files.writeString(plugins.resolve("enabled.txt"), "test.alpha\n", StandardCharsets.UTF_8);
        System.setProperty("spw.updater.pluginsRoot", plugins.toString());
        System.setProperty("spw.updater.dataDir", root.resolve("data").toString());
        PluginContext context = new PluginContext("dev.saltupdater", "1.0.0",
                plugins.resolve("alpha-1.0.0").toString(), "1.19.0", Channel.MS);
        AppPaths paths = AppPaths.create(context);
        List<ModInfo> mods = new ModScanner(paths).scan();
        eq("scanner count", 2, mods.size());
        ModInfo alpha = mods.stream().filter(mod -> mod.id.equals("test.alpha")).findFirst().orElseThrow();
        eq("scanner name", "Alpha", alpha.name);
        eq("scanner repo", "https://github.com/owner/alpha", alpha.openSourceUrl);
        eq("scanner enabled", true, alpha.enabled);
        eq("scanner package", true, alpha.packageFile != null);
        ModInfo beta = mods.stream().filter(mod -> mod.id.equals("test.beta")).findFirst().orElseThrow();
        eq("scanner disabled", false, beta.enabled);
    }

    private static void testValidator(Path root) throws Exception {
        Path packageFile = root.resolve("valid.spmod");
        makePackage(packageFile, "test.plugin", "1.2.0", "Test Plugin", "classes/Test.class");
        ModInfo mod = new ModInfo("test.plugin", "Test Plugin", "1.0.0", "Author", "", "",
                "test-1.0.0", root.resolve("plugins/test-1.0.0"), null, true, false);
        ReleaseInfo release = new ReleaseInfo("v1.2.0", "v1.2.0", "", "", false, "",
                Version.parse("1.2.0"), List.of(new AssetInfo("test.spmod", "", 100, "", "")));
        PackageValidator validator = new PackageValidator();
        PackageValidator.PackageInfo info = validator.validate(packageFile, mod, release);
        eq("validator id", "test.plugin", info.id());
        eq("validator version", "1.2.0", info.version());

        Path wrong = root.resolve("wrong.spmod");
        makePackage(wrong, "other.plugin", "1.2.0", "Wrong", "classes/Test.class");
        UpdateError error = expectError(() -> validator.validate(wrong, mod, release));
        eq("wrong id code", "PKG-ID-MISMATCH", error.code());

        Path slip = root.resolve("slip.spmod");
        makePackage(slip, "test.plugin", "1.2.0", "Slip", "../escape.txt");
        UpdateError slipError = expectError(() -> validator.validate(slip, mod, release));
        eq("zip slip code", "PKG-PATH", slipError.code());
    }

    private static void testInstall(Path root) throws Exception {
        Path plugins = root.resolve("plugins");
        Files.createDirectories(plugins);
        makePlugin(plugins, "test-1.0.0", "test.plugin", "1.0.0", "Test", "https://github.com/owner/test");
        makePackage(plugins.resolve("test-1.0.0.spmod"), "test.plugin", "1.0.0", "Test",
                "classes/dev/saltupdater/core/Test.class");
        Path newPackage = root.resolve("test-1.2.0.spmod");
        makePackage(newPackage, "test.plugin", "1.2.0", "Test", "classes/dev/saltupdater/core/Test.class");
        System.setProperty("spw.updater.pluginsRoot", plugins.toString());
        System.setProperty("spw.updater.dataDir", root.resolve("data").toString());
        PluginContext context = new PluginContext("dev.saltupdater", "1.0.0",
                plugins.resolve("test-1.0.0").toString(), "1.19.0", Channel.MS);
        AppPaths paths = AppPaths.create(context);
        Settings settings = new Settings();
        InstallService service = new InstallService(paths, settings);
        ModInfo mod = new ModInfo("test.plugin", "Test", "1.0.0", "Author", "", "",
                "test-1.0.0", plugins.resolve("test-1.0.0"), plugins.resolve("test-1.0.0.spmod"),
                true, false);
        ReleaseInfo release = new ReleaseInfo("v1.2.0", "v1.2.0", "", "", false, "",
                Version.parse("1.2.0"), List.of(new AssetInfo("test-1.2.0.spmod", "", 100, "", "")));
        InstallService.InstallOutcome outcome = service.install(mod, newPackage, release, true);
        eq("install status", InstallService.Status.DIRECT, outcome.status());
        eq("new dir exists", true, Files.isDirectory(plugins.resolve("test-1.2.0")));
        eq("new package exists", true, Files.isRegularFile(plugins.resolve("test-1.2.0.spmod")));
        eq("old dir removed", false, Files.exists(plugins.resolve("test-1.0.0")));
    }

    private static void testMarketInstall(Path root) throws Exception {
        Path plugins = root.resolve("plugins");
        Files.createDirectories(plugins);
        System.setProperty("spw.updater.pluginsRoot", plugins.toString());
        System.setProperty("spw.updater.dataDir", root.resolve("data").toString());
        Path packageFile = root.resolve("market.spmod");
        makePackage(packageFile, "market.plugin", "1.2.0", "Market Plugin", "classes/Market.class");
        PluginContext context = new PluginContext("dev.saltupdater", "1.1.0",
                plugins.resolve("dummy").toString(), "1.19.0", Channel.MS);
        AppPaths paths = AppPaths.create(context);
        InstallService service = new InstallService(paths, new Settings());
        PackageValidator.PackageInfo info = new PackageValidator().inspectNew(packageFile, null);
        InstallService.InstallOutcome outcome = service.installNew(info, packageFile, null, false);
        eq("market install", InstallService.Status.DIRECT, outcome.status());
        eq("market dir", true, Files.isDirectory(plugins.resolve("market.plugin-1.2.0")));
        eq("market package", true, Files.isRegularFile(plugins.resolve("market.plugin-1.2.0.spmod")));
    }

    private static void testBackupControls(Path root) throws Exception {
        Path plugins = root.resolve("plugins");
        Files.createDirectories(plugins);
        System.setProperty("spw.updater.pluginsRoot", plugins.toString());
        System.setProperty("spw.updater.dataDir", root.resolve("data").toString());
        makePlugin(plugins, "backup-no-1.0.0", "test.backup.no", "1.0.0", "No Backup",
                "https://github.com/owner/no-backup");
        Path newPackage = root.resolve("backup-no-1.2.0.spmod");
        makePackage(newPackage, "test.backup.no", "1.2.0", "No Backup", "classes/Test.class");
        PluginContext context = new PluginContext("dev.saltupdater", "1.0.0",
                plugins.resolve("backup-no-1.0.0").toString(), "1.19.0", Channel.MS);
        AppPaths paths = AppPaths.create(context);
        Settings settings = new Settings();
        settings.backupEnabled = false;
        InstallService service = new InstallService(paths, settings);
        ModInfo mod = new ModInfo("test.backup.no", "No Backup", "1.0.0", "Author", "", "",
                "backup-no-1.0.0", plugins.resolve("backup-no-1.0.0"),
                plugins.resolve("backup-no-1.0.0.spmod"), true, false);
        ReleaseInfo release = new ReleaseInfo("v1.2.0", "v1.2.0", "", "", false, "",
                Version.parse("1.2.0"), List.of(new AssetInfo("x.spmod", "", 100, "", "")));
        InstallService.InstallOutcome outcome = service.install(mod, newPackage, release, true);
        eq("no-backup install", InstallService.Status.DIRECT, outcome.status());
        eq("no-backup empty", 0, service.backupStats().entries());

        makePlugin(plugins, "backup-yes-1.0.0", "test.backup.yes", "1.0.0", "Yes Backup",
                "https://github.com/owner/yes-backup");
        Path yesPackage = root.resolve("backup-yes-1.2.0.spmod");
        makePackage(yesPackage, "test.backup.yes", "1.2.0", "Yes Backup", "classes/Test.class");
        ModInfo yesMod = new ModInfo("test.backup.yes", "Yes Backup", "1.0.0", "Author", "", "",
                "backup-yes-1.0.0", plugins.resolve("backup-yes-1.0.0"),
                plugins.resolve("backup-yes-1.0.0.spmod"), true, false);
        settings.backupEnabled = true;
        ReleaseInfo yesRelease = new ReleaseInfo("v1.2.0", "v1.2.0", "", "", false, "",
                Version.parse("1.2.0"), List.of(new AssetInfo("x.spmod", "", 100, "", "")));
        service.install(yesMod, yesPackage, yesRelease, true);
        eq("backup created", true, service.backupStats().entries() > 0);
        eq("clear backups", true, service.clearBackups() > 0);
        eq("backup cleared", 0, service.backupStats().entries());
    }

    private static void makePlugin(Path plugins, String artifact, String id, String version,
                                   String name, String repo) throws Exception {
        Path dir = plugins.resolve(artifact);
        Path manifest = dir.resolve("classes/META-INF/MANIFEST.MF");
        writeManifest(manifest, id, version, name, repo);
        makePackage(plugins.resolve(artifact + ".spmod"), id, version, name,
                "classes/example/Test.class");
    }

    private static void makePackage(Path file, String id, String version, String name, String extraEntry)
            throws Exception {
        Files.createDirectories(file.toAbsolutePath().getParent());
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            Manifest root = new Manifest();
            root.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
            root.write(zip);
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("classes/META-INF/MANIFEST.MF"));
            Manifest full = manifest(id, version, name, "");
            full.write(zip);
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry(extraEntry));
            zip.write(new byte[]{1, 2, 3});
            zip.closeEntry();
        }
    }

    private static void writeManifest(Path file, String id, String version, String name, String repo)
            throws Exception {
        Files.createDirectories(file.getParent());
        try (OutputStream out = Files.newOutputStream(file)) {
            manifest(id, version, name, repo).write(out);
        }
    }

    private static Manifest manifest(String id, String version, String name, String repo) {
        Manifest manifest = new Manifest();
        Attributes attributes = manifest.getMainAttributes();
        attributes.put(Attributes.Name.MANIFEST_VERSION, "1.0");
        attributes.putValue("Plugin-Class", "example.Main");
        attributes.putValue("Plugin-Id", id);
        attributes.putValue("Plugin-Version", version);
        attributes.putValue("Plugin-Name", name);
        attributes.putValue("Plugin-Open-Source-Url", repo);
        return manifest;
    }

    private interface Throwing {
        void run() throws Exception;
    }

    private static UpdateError expectError(Throwing action) throws Exception {
        try {
            action.run();
            throw new AssertionError("expected UpdateError");
        } catch (UpdateError error) {
            return error;
        }
    }

    private static void eq(String name, Object expected, Object actual) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        if (ok) {
            passed++;
            System.out.println("PASS " + name);
        } else {
            failed++;
            System.out.println("FAIL " + name + " expected=" + expected + " actual=" + actual);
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
