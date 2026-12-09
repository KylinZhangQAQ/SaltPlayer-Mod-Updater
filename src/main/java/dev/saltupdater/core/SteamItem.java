package dev.saltupdater.core;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/** One Steam Workshop item (metadata only; files are managed by Steam). */
public record SteamItem(
        String id,
        String title,
        String description,
        String previewUrl,
        long fileSize,
        long subscriptions,
        long views,
        long updatedAt,
        String url
) {
    public String updatedText() {
        if (updatedAt <= 0) {
            return "时间未知";
        }
        return DateTimeFormatter.ofPattern("yyyy-MM-dd")
                .withZone(ZoneId.systemDefault())
                .format(Instant.ofEpochSecond(updatedAt));
    }

    public String subscriptionsText() {
        return subscriptions > 0 ? subscriptions + " 订阅" : "订阅数未知";
    }

    public String snippet(int max) {
        String text = description == null ? "" : description.replace("\r", "").replace("\n", " ").trim();
        text = text.replaceAll("\\s+", " ");
        if (text.length() <= max) {
            return text;
        }
        return text.substring(0, Math.max(0, max - 1)) + "…";
    }

    /**
     * Best author-provided GitHub repository from the description.  A Workshop
     * description often links to related plugins too, so only accept a repo
     * whose name shares a meaningful token with this item's title.
     */
    public String githubUrl() {
        if (description == null) {
            return "";
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("https?://github\\.com/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")
                .matcher(description);
        String best = "";
        int bestScore = 0;
        while (matcher.find()) {
            String url = matcher.group();
            String repoName = url.substring(url.lastIndexOf('/') + 1);
            int score = overlapScore(title, repoName);
            if (score > bestScore) {
                bestScore = score;
                best = url;
            }
        }
        return best;
    }

    public RepoStore.GitHubRepo githubRepo() {
        return RepoStore.normalize(githubUrl());
    }

    private static int overlapScore(String title, String repoName) {
        java.util.Set<String> titleWords = words(title);
        int score = 0;
        java.util.Set<String> stop = java.util.Set.of(
                "spw", "salt", "player", "for", "the", "and", "plugin", "mod", "app", "windows", "win");
        for (String word : words(repoName)) {
            if (word.length() < 3 || stop.contains(word)) {
                continue;
            }
            for (String candidate : titleWords) {
                if (candidate.length() < 3) {
                    continue;
                }
                if (candidate.equals(word)
                        || (candidate.length() >= 4 && word.startsWith(candidate))
                        || (word.length() >= 4 && candidate.startsWith(word))) {
                    score++;
                    break;
                }
            }
        }
        return score;
    }

    private static java.util.Set<String> words(String value) {
        java.util.Set<String> result = new java.util.HashSet<>();
        if (value == null) {
            return result;
        }
        for (String part : value.toLowerCase(java.util.Locale.ROOT)
                .split("[^a-z0-9\\u4e00-\\u9fa5]+")) {
            if (!part.isBlank()) {
                result.add(part);
            }
        }
        return result;
    }
}
