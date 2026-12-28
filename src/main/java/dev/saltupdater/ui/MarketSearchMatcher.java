package dev.saltupdater.ui;

import dev.saltupdater.core.GitHubRepoItem;
import dev.saltupdater.core.SteamItem;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pure, UI-independent local search matcher & relevance ranker for the Plugin Market.
 *
 * <p>Key guarantees:</p>
 * <ul>
 *   <li>Unicode NFKC normalization (handles full-width/half-width ASCII & punctuation)
 *       + whitespace trimming/collapsing + {@link Locale#ROOT} case folding.</li>
 *   <li>Preserves meaningful punctuation ({@code -}, {@code _}, {@code /}, {@code .}) so
 *       distinct author handles and repository slugs are never conflated.</li>
 *   <li>Multi-keyword AND semantics across all searchable fields (order-independent,
 *       cross-field hits supported, e.g. {@code "Kylin Music"}).</li>
 *   <li>Explicit 8-tier relevance ranking with multi-field hit bonus and preserved
 *       match metadata for deterministic testing and stable tie-breaking.</li>
 * </ul>
 */
public final class MarketSearchMatcher {
    public enum Field {
        PLUGIN_NAME,
        AUTHOR_LOGIN,
        AUTHOR_DISPLAY_NAME,
        REPO_NAME,
        DESCRIPTION
    }

    public enum MatchType {
        NONE(0),
        DESCRIPTION_CONTAINS(1500),
        AUTHOR_LOGIN_CONTAINS(2800),
        PLUGIN_NAME_CONTAINS(3200),
        REPO_NAME_CONTAINS(3800),
        REPO_NAME_PREFIX(4200),
        REPO_NAME_EXACT(4600),
        AUTHOR_DISPLAY_CONTAINS(5000),
        AUTHOR_DISPLAY_PREFIX(5600),
        AUTHOR_DISPLAY_EXACT(6200),
        AUTHOR_LOGIN_PREFIX(6800),
        PLUGIN_NAME_PREFIX(7500),
        AUTHOR_LOGIN_EXACT(9000),
        PLUGIN_NAME_EXACT(10000);

        public final int score;

        MatchType(int score) {
            this.score = score;
        }
    }

    public record SearchableItem(
            String pluginName,
            String authorLogin,
            String authorDisplayName,
            String repoName,
            String description
    ) {
        public static SearchableItem fromGitHub(GitHubRepoItem item) {
            if (item == null) {
                return new SearchableItem("", "", "", "", "");
            }
            String login = item.owner() == null ? "" : item.owner();
            String repo = item.fullName() != null && !item.fullName().isBlank()
                    ? item.fullName()
                    : (item.repo() != null ? item.repo().slug() : "");
            return new SearchableItem(
                    item.name() == null ? "" : item.name(),
                    login,
                    "",
                    repo,
                    item.description() == null ? "" : item.description()
            );
        }

        public static SearchableItem fromSteam(SteamItem item) {
            if (item == null) {
                return new SearchableItem("", "", "", "", "");
            }
            String ghUrl = item.githubUrl();
            String repoSlug = extractGitHubSlug(ghUrl);
            String login = "";
            if (!repoSlug.isEmpty() && repoSlug.contains("/")) {
                login = repoSlug.substring(0, repoSlug.indexOf('/'));
            }
            return new SearchableItem(
                    item.title() == null ? "" : item.title(),
                    login,
                    "Steam 创意工坊",
                    repoSlug,
                    item.description() == null ? "" : item.description()
            );
        }
    }

    public record MatchResult(
            boolean matched,
            int score,
            MatchType bestMatchType,
            Set<Field> matchedFields
    ) {
        public static final MatchResult NO_MATCH = new MatchResult(false, 0, MatchType.NONE, Set.of());
    }

    public record ParsedQuery(String normalized, List<String> tokens) {
        public boolean isEmpty() {
            return tokens.isEmpty();
        }
    }

    private static final int MULTI_FIELD_BONUS_PER_EXTRA_FIELD = 250;

    private MarketSearchMatcher() {
    }

    /**
     * Normalizes text using Unicode NFKC, trims leading/trailing whitespace, collapses
     * internal whitespace runs to a single ASCII space, and lowercases with {@link Locale#ROOT}.
     */
    public static String normalize(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC);
        StringBuilder sb = new StringBuilder(nfkc.length());
        boolean inSpace = true;
        for (int i = 0; i < nfkc.length(); i++) {
            char c = nfkc.charAt(i);
            if (Character.isWhitespace(c)) {
                if (!inSpace) {
                    sb.append(' ');
                    inSpace = true;
                }
            } else {
                sb.append(c);
                inSpace = false;
            }
        }
        int len = sb.length();
        if (len > 0 && sb.charAt(len - 1) == ' ') {
            sb.setLength(len - 1);
        }
        return sb.toString().toLowerCase(Locale.ROOT);
    }

    /** Parses and deduplicates whitespace-separated normalized keywords. */
    public static ParsedQuery parseQuery(String rawQuery) {
        String norm = normalize(rawQuery);
        if (norm.isEmpty()) {
            return new ParsedQuery("", List.of());
        }
        String[] parts = norm.split(" ");
        Set<String> unique = new LinkedHashSet<>();
        for (String p : parts) {
            if (!p.isEmpty()) {
                unique.add(p);
            }
        }
        return new ParsedQuery(norm, List.copyOf(unique));
    }

    public static MatchResult match(String rawQuery, SearchableItem item) {
        return match(parseQuery(rawQuery), item);
    }

    public static MatchResult match(ParsedQuery query, SearchableItem item) {
        if (query == null || query.isEmpty()) {
            return new MatchResult(true, 0, MatchType.NONE, Set.of());
        }
        if (item == null) {
            return MatchResult.NO_MATCH;
        }

        String name = normalize(item.pluginName());
        String login = normalize(item.authorLogin());
        String display = normalize(item.authorDisplayName());
        String repo = normalize(item.repoName());
        String desc = normalize(item.description());

        EnumSet<Field> allMatchedFields = EnumSet.noneOf(Field.class);
        MatchType bestOverall = MatchType.NONE;
        int tokenScoreSum = 0;

        for (String token : query.tokens()) {
            TokenHit hit = matchToken(token, name, login, display, repo, desc);
            if (hit == null) {
                return MatchResult.NO_MATCH;
            }
            allMatchedFields.addAll(hit.fields);
            if (hit.bestType.score > bestOverall.score) {
                bestOverall = hit.bestType;
            }
            tokenScoreSum += hit.bestType.score;
        }

        // Full normalized phrase evaluation so exact/prefix whole-query matches
        // always rank ahead of looser multi-token or substring matches.
        int phraseScore = 0;
        if (query.tokens().size() == 1) {
            phraseScore = bestOverall.score;
        } else {
            TokenHit phraseHit = matchToken(query.normalized(), name, login, display, repo, desc);
            if (phraseHit != null) {
                if (phraseHit.bestType.score > bestOverall.score) {
                    bestOverall = phraseHit.bestType;
                }
                phraseScore = phraseHit.bestType.score;
                allMatchedFields.addAll(phraseHit.fields);
            }
        }

        int avgTokenScore = tokenScoreSum / query.tokens().size();
        int primaryScore = Math.max(phraseScore, bestOverall.score);
        int extraFieldBonus = Math.max(0, allMatchedFields.size() - 1) * MULTI_FIELD_BONUS_PER_EXTRA_FIELD;
        int totalScore = primaryScore * 2 + avgTokenScore + extraFieldBonus;

        return new MatchResult(true, totalScore, bestOverall, Set.copyOf(allMatchedFields));
    }

    private record TokenHit(MatchType bestType, EnumSet<Field> fields) {
    }

    private static TokenHit matchToken(
            String token,
            String name,
            String login,
            String display,
            String repo,
            String desc) {
        EnumSet<Field> fields = EnumSet.noneOf(Field.class);
        MatchType best = MatchType.NONE;

        if (!name.isEmpty()) {
            MatchType t = classify(token, name,
                    MatchType.PLUGIN_NAME_EXACT, MatchType.PLUGIN_NAME_PREFIX, MatchType.PLUGIN_NAME_CONTAINS);
            if (t != MatchType.NONE) {
                fields.add(Field.PLUGIN_NAME);
                if (t.score > best.score) best = t;
            }
        }
        if (!login.isEmpty()) {
            MatchType t = classify(token, login,
                    MatchType.AUTHOR_LOGIN_EXACT, MatchType.AUTHOR_LOGIN_PREFIX, MatchType.AUTHOR_LOGIN_CONTAINS);
            if (t != MatchType.NONE) {
                fields.add(Field.AUTHOR_LOGIN);
                if (t.score > best.score) best = t;
            }
        }
        if (!display.isEmpty()) {
            MatchType t = classify(token, display,
                    MatchType.AUTHOR_DISPLAY_EXACT, MatchType.AUTHOR_DISPLAY_PREFIX, MatchType.AUTHOR_DISPLAY_CONTAINS);
            if (t != MatchType.NONE) {
                fields.add(Field.AUTHOR_DISPLAY_NAME);
                if (t.score > best.score) best = t;
            }
        }
        if (!repo.isEmpty()) {
            MatchType t = classify(token, repo,
                    MatchType.REPO_NAME_EXACT, MatchType.REPO_NAME_PREFIX, MatchType.REPO_NAME_CONTAINS);
            if (t != MatchType.NONE) {
                fields.add(Field.REPO_NAME);
                if (t.score > best.score) best = t;
            }
        }
        if (!desc.isEmpty() && desc.contains(token)) {
            fields.add(Field.DESCRIPTION);
            if (MatchType.DESCRIPTION_CONTAINS.score > best.score) {
                best = MatchType.DESCRIPTION_CONTAINS;
            }
        }

        if (fields.isEmpty()) {
            return null;
        }
        return new TokenHit(best, fields);
    }

    private static MatchType classify(
            String token,
            String fieldValue,
            MatchType exact,
            MatchType prefix,
            MatchType contains) {
        if (fieldValue.equals(token)) {
            return exact;
        }
        if (fieldValue.startsWith(token)) {
            return prefix;
        }
        if (fieldValue.contains(token)) {
            return contains;
        }
        return MatchType.NONE;
    }

    private static String extractGitHubSlug(String url) {
        if (url == null || url.isBlank()) {
            return "";
        }
        int idx = url.toLowerCase(Locale.ROOT).indexOf("github.com/");
        if (idx < 0) {
            return "";
        }
        String rest = url.substring(idx + "github.com/".length());
        String[] parts = rest.split("/");
        if (parts.length >= 2) {
            String owner = parts[0].trim();
            String repo = parts[1].trim();
            if (repo.endsWith(".git")) {
                repo = repo.substring(0, repo.length() - 4);
            }
            if (!owner.isEmpty() && !repo.isEmpty()) {
                return owner + "/" + repo;
            }
        }
        return "";
    }
}
