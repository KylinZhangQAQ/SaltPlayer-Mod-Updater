package dev.saltupdater.core;

/** One GitHub repository returned by the plugin topic search. */
public record GitHubRepoItem(
        String owner,
        String name,
        String fullName,
        String description,
        int stars,
        String updatedAt,
        String htmlUrl,
        String avatarUrl,
        RepoStore.GitHubRepo repo
) {
    public String shortDescription(int max) {
        if (description == null || description.isBlank()) {
            return "作者没有填写仓库简介。";
        }
        String text = description.replace('\n', ' ').trim();
        if (text.length() <= max) {
            return text;
        }
        return text.substring(0, Math.max(0, max - 1)) + "…";
    }
}
