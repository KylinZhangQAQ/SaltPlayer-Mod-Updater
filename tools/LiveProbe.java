import dev.saltupdater.core.AssetInfo;
import dev.saltupdater.core.GitHubClient;
import dev.saltupdater.core.ModInfo;
import dev.saltupdater.core.ReleaseInfo;
import dev.saltupdater.core.RepoStore;
import dev.saltupdater.core.Settings;
import dev.saltupdater.core.UpdateError;

import java.util.List;

/** Live GitHub API probe used during development. */
public class LiveProbe {
    public static void main(String[] args) {
        Settings settings = new Settings();
        GitHubClient client = new GitHubClient(settings);
        String[][] repos = {
                {"spw-lyrics", "GaBoron/SPW-Lyrics"},
                {"com.jethuit.spw.listenstats", "Jethuit/SPW-Listen-Stats"},
                {"dev.saltartist", "asukua/salt-artist"},
                {"io.github.gaboron.amllspw", "GaBoron/AMLL-into-SPW"},
                {"zmxlsss666.saltlyric", "zmxlsss666/SaltLyricPlugin"}
        };
        for (String[] entry : repos) {
            RepoStore.GitHubRepo repo = RepoStore.normalize("https://github.com/" + entry[1]);
            ModInfo mod = new ModInfo(entry[0], entry[0], "0.0.1", "", "", repo.htmlUrl(),
                    entry[0] + "-0.0.1", null, null, true, false);
            System.out.println("== " + entry[1]);
            try {
                ReleaseInfo release = client.latestRelease(mod, repo);
                System.out.println("tag=" + release.tag() + " version=" + release.displayVersion()
                        + " name=" + release.title() + " pre=" + release.prerelease());
                List<AssetInfo> assets = release.assets();
                for (AssetInfo asset : assets) {
                    System.out.println("  asset " + asset.name() + " size=" + asset.size()
                            + " digest=" + asset.digest());
                }
                AssetInfo selected = client.selectAsset(release, mod);
                System.out.println("  selected=" + selected.name());
            } catch (UpdateError error) {
                System.out.println("ERROR " + error.code() + " " + error.userMessage() + " / " + error.suggestion());
            }
        }
    }
}
