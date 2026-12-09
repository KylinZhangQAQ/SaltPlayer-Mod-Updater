import com.xuncorp.spw.workshop.api.Channel;
import com.xuncorp.spw.workshop.api.PluginContext;
import dev.saltupdater.core.AppPaths;
import dev.saltupdater.core.AssetInfo;
import dev.saltupdater.core.Downloader;
import dev.saltupdater.core.GitHubClient;
import dev.saltupdater.core.InstallService;
import dev.saltupdater.core.ModInfo;
import dev.saltupdater.core.PackageValidator;
import dev.saltupdater.core.ReleaseInfo;
import dev.saltupdater.core.RepoStore;
import dev.saltupdater.core.Settings;
import dev.saltupdater.core.Version;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;

/** End-to-end live download + validation + install against a safe fixture. */
public class LiveDownloadTest {
    public static void main(String[] args) throws Exception {
        Path root = Path.of("build/live").toAbsolutePath().normalize();
        delete(root);
        Path plugins = root.resolve("plugins");
        Files.createDirectories(plugins.resolve("SPW-Stats-v0.4.0/classes/META-INF"));
        Files.writeString(plugins.resolve("SPW-Stats-v0.4.0/classes/META-INF/MANIFEST.MF"),
                manifest("com.jethuit.spw.listenstats", "0.4.0", "听歌统计"), StandardCharsets.UTF_8);
        System.setProperty("spw.updater.pluginsRoot", plugins.toString());
        System.setProperty("spw.updater.dataDir", root.resolve("data").toString());
        PluginContext context = new PluginContext("dev.saltupdater", "1.0.0",
                plugins.resolve("SPW-Stats-v0.4.0").toString(), "1.19.0", Channel.MS);
        AppPaths paths = AppPaths.create(context);
        Settings settings = new Settings();
        RepoStore.GitHubRepo repo = RepoStore.normalize("https://github.com/Jethuit/SPW-Listen-Stats");
        ModInfo mod = new ModInfo("com.jethuit.spw.listenstats", "听歌统计", "0.4.0", "Jethuit", "",
                repo.htmlUrl(), "SPW-Stats-v0.4.0", plugins.resolve("SPW-Stats-v0.4.0"), null, true, false);
        AssetInfo asset = new AssetInfo("SPW-Stats-v0.4.1.spmod",
                "https://github.com/Jethuit/SPW-Listen-Stats/releases/download/v0.4.1/SPW-Stats-v0.4.1.spmod",
                17_812_372, "application/octet-stream",
                "sha256:494e1d371eb9e68701bde45f66a705d5ea5221afe4ec8ae52e473612bb22a152");
        ReleaseInfo release = new ReleaseInfo("v0.4.1", "v0.4.1", "", "", false, "",
                Version.parse("0.4.1"), List.of(asset));
        System.out.println("release=" + release.displayVersion() + " asset=" + asset.name() + " size=" + asset.size());
        Downloader downloader = new Downloader(settings);
        Path target = paths.downloadsDir.resolve(asset.name());
        Downloader.CancelToken cancel = new Downloader.CancelToken();
        long started = System.nanoTime();
        downloader.download(asset, target, progress -> {
            if (progress.percent() >= 0 && progress.percent() % 20 == 0) {
                System.out.println("  " + progress.percent() + "% " + progress.humanBytes() + "/"
                        + progress.humanTotal() + " " + progress.humanSpeed());
            }
        }, cancel);
        System.out.println("downloaded in " + ((System.nanoTime() - started) / 1_000_000) + "ms -> " + target);

        PackageValidator validator = new PackageValidator();
        PackageValidator.PackageInfo info = validator.validate(target, mod, release);
        System.out.println("validated id=" + info.id() + " version=" + info.version());

        InstallService installer = new InstallService(paths, settings);
        InstallService.InstallOutcome outcome = installer.install(mod, target, release, true);
        System.out.println("install=" + outcome.status() + " " + outcome.message());
        System.out.println("new dir=" + Files.isDirectory(plugins.resolve("SPW-Stats-v0.4.1")));
        System.out.println("new pkg=" + Files.isRegularFile(plugins.resolve("SPW-Stats-v0.4.1.spmod")));
        System.out.println("old dir=" + Files.exists(plugins.resolve("SPW-Stats-v0.4.0")));
    }

    private static String manifest(String id, String version, String name) {
        return "Manifest-Version: 1.0\nPlugin-Class: example.Main\nPlugin-Id: " + id
                + "\nPlugin-Version: " + version + "\nPlugin-Name: " + name + "\n\n";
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
