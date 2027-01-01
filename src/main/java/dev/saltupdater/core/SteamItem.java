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

    private static final java.util.regex.Pattern GITHUB_URL_PATTERN = java.util.regex.Pattern.compile(
            "https?://(?:www\\.)?github\\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)(/[^\\s\"'<>\\[\\]()]*)?",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    private static final java.util.Set<String> RESERVED_GITHUB_OWNERS = java.util.Set.of(
            "topics", "orgs", "users", "marketplace", "sponsors", "settings", "features",
            "about", "pricing", "login", "join", "search", "explore", "notifications",
            "pulls", "issues", "collections", "events", "trending", "site", "enterprise",
            "apps", "codespaces", "copilot", "security", "customer-stories", "readme");

    private static final java.util.regex.Pattern HTML_BR = java.util.regex.Pattern.compile(
            "(?i)<br\\s*/?>");
    private static final java.util.regex.Pattern HTML_LI_START = java.util.regex.Pattern.compile(
            "(?i)<li(?:\\s[^<>]*)?>");
    private static final java.util.regex.Pattern HTML_LINE_END = java.util.regex.Pattern.compile(
            "(?i)</(?:li|tr)\\s*>");
    private static final java.util.regex.Pattern HTML_PARAGRAPH = java.util.regex.Pattern.compile(
            "(?i)</?(?:p|div|h[1-6])(?:\\s[^<>]*)?>");
    private static final java.util.regex.Pattern HTML_HR = java.util.regex.Pattern.compile(
            "(?i)<hr\\s*/?>");
    private static final java.util.regex.Pattern HTML_TAG = java.util.regex.Pattern.compile(
            "(?i)</?(?:a|b|i|u|strong|em|span|div|p|br|hr|img|font|small|big|sub|sup|ul|ol|li|h[1-6])(?:\\s[^<>]*)?/?>");
    private static final java.util.regex.Pattern NUMERIC_ENTITY = java.util.regex.Pattern.compile(
            "&#(x?[0-9a-fA-F]+);", java.util.regex.Pattern.CASE_INSENSITIVE);

    /**
     * Best author-provided GitHub repository from the Workshop description.
     *
     * <p>Supports both English and CJK-titled Workshop items, multiple GitHub links
     * (distinguishing the item's own repository from companion/dependency plugins),
     * {@code /releases}, {@code /releases/latest}, {@code /issues}, {@code /blob/...},
     * query parameters, fragments, and {@code .git} suffixes.</p>
     */
    public String githubUrl() {
        if (description == null || description.isBlank()) {
            return "";
        }
        java.util.regex.Matcher matcher = GITHUB_URL_PATTERN.matcher(description);
        java.util.Map<String, String> canonicalByKey = new java.util.LinkedHashMap<>();
        java.util.Map<String, Integer> scoreByKey = new java.util.LinkedHashMap<>();
        java.util.Map<String, Integer> countByKey = new java.util.LinkedHashMap<>();

        while (matcher.find()) {
            String owner = matcher.group(1);
            String rawRepo = matcher.group(2);
            String tail = matcher.group(3) == null ? "" : matcher.group(3);
            if (owner == null || rawRepo == null) {
                continue;
            }
            String ownerLower = owner.toLowerCase(java.util.Locale.ROOT);
            if (RESERVED_GITHUB_OWNERS.contains(ownerLower)) {
                continue;
            }
            String repoName = cleanRepoSegment(rawRepo);
            if (repoName.isEmpty() || ".".equals(repoName) || "..".equals(repoName)) {
                continue;
            }
            String slugKey = ownerLower + "/" + repoName.toLowerCase(java.util.Locale.ROOT);
            canonicalByKey.putIfAbsent(slugKey, "https://github.com/" + owner + "/" + repoName);

            int seen = countByKey.getOrDefault(slugKey, 0) + 1;
            countByKey.put(slugKey, seen);

            int delta = 0;
            if (seen == 1) {
                delta += overlapScore(title, repoName) * 10;
            } else if (seen <= 4) {
                delta += 2;
            }

            String tailLower = tail.toLowerCase(java.util.Locale.ROOT);
            if (tailLower.startsWith("/releases")) {
                delta += 8;
            } else if (tailLower.startsWith("/issues")
                    || tailLower.startsWith("/blob/")
                    || tailLower.startsWith("/tree/")
                    || tailLower.startsWith("/wiki")
                    || tailLower.startsWith("/discussions")) {
                delta += 3;
            }

            int ctxStart = Math.max(0, matcher.start() - 70);
            int ctxEnd = Math.min(description.length(), matcher.end() + 70);
            String ctx = description.substring(ctxStart, ctxEnd).toLowerCase(java.util.Locale.ROOT);
            if (containsAny(ctx,
                    "项目主页", "开源", "源码", "最新版本", "下载", "仓库",
                    "homepage", "source code", "repository", "latest release", "github 项目")) {
                delta += 4;
            }
            if (containsAny(ctx,
                    "搭配", "配合", "配套", "依赖", "同作者开发", "原创", "上游",
                    "companion", "requires", "based on", "powered by")) {
                delta -= 6;
            }

            scoreByKey.put(slugKey, scoreByKey.getOrDefault(slugKey, 0) + delta);
        }

        if (canonicalByKey.isEmpty()) {
            return "";
        }
        String bestKey = "";
        int bestScore = Integer.MIN_VALUE;
        for (var entry : scoreByKey.entrySet()) {
            if (entry.getValue() > bestScore) {
                bestScore = entry.getValue();
                bestKey = entry.getKey();
            }
        }
        if (bestKey.isEmpty()) {
            return "";
        }
        if (canonicalByKey.size() == 1) {
            return bestScore >= 0 ? canonicalByKey.get(bestKey) : "";
        }
        return bestScore > 0 ? canonicalByKey.get(bestKey) : "";
    }

    private static String cleanRepoSegment(String raw) {
        String s = raw == null ? "" : raw.trim();
        while (!s.isEmpty() && ".,;:!?)}\"'".indexOf(s.charAt(s.length() - 1)) >= 0) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.toLowerCase(java.util.Locale.ROOT).endsWith(".git")) {
            s = s.substring(0, s.length() - 4);
        }
        return s;
    }

    private static boolean containsAny(String text, String... needles) {
        for (String n : needles) {
            if (text.contains(n)) {
                return true;
            }
        }
        return false;
    }

    public RepoStore.GitHubRepo githubRepo() {
        return RepoStore.normalize(githubUrl());
    }

    /**
     * Full, reader-facing Workshop description for the detail pane.
     *
     * <p>{@link #snippet(int)} intentionally collapses whitespace and truncates for list rows.
     * The detail view must not reuse that summary. This method keeps paragraph/list line breaks
     * from the cleaned description, removes the lightweight BBCode-to-HTML tags emitted by
     * {@link SteamWorkshopClient#cleanBbcode(String)} while preserving their inner text, and
     * decodes common HTML entities without altering the stored source description.</p>
     */
    public String detailDescription() {
        if (description == null || description.isBlank()) {
            return "";
        }
        String text = description.replace("\r\n", "\n").replace('\r', '\n');
        text = HTML_BR.matcher(text).replaceAll("\n");
        text = HTML_LI_START.matcher(text).replaceAll("\n• ");
        text = HTML_LINE_END.matcher(text).replaceAll("\n");
        text = HTML_HR.matcher(text).replaceAll("\n\n");
        text = HTML_PARAGRAPH.matcher(text).replaceAll("\n\n");
        text = HTML_TAG.matcher(text).replaceAll("");
        text = decodeHtmlEntities(text);
        text = text.replace('\u00A0', ' ');
        text = text.replaceAll("[\\t\\u000B\\f]+", " ");
        text = text.replaceAll(" *\\n *", "\n");
        text = text.replaceAll("\\n{3,}", "\n\n");
        return text.trim();
    }

    private static String decodeHtmlEntities(String value) {
        String text = value.replace("&nbsp;", " ").replace("&ensp;", " ").replace("&emsp;", " ");
        java.util.regex.Matcher matcher = NUMERIC_ENTITY.matcher(text);
        StringBuffer decoded = new StringBuffer();
        while (matcher.find()) {
            String token = matcher.group(1);
            int codePoint = -1;
            try {
                if (token.startsWith("x") || token.startsWith("X")) {
                    codePoint = Integer.parseInt(token.substring(1), 16);
                } else {
                    codePoint = Integer.parseInt(token, 10);
                }
            } catch (NumberFormatException ignored) {
                // Keep malformed entities verbatim.
            }
            String replacement = codePoint > 0 && Character.isValidCodePoint(codePoint)
                    ? new String(Character.toChars(codePoint))
                    : matcher.group();
            matcher.appendReplacement(decoded, java.util.regex.Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(decoded);
        return decoded.toString()
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&amp;", "&");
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
