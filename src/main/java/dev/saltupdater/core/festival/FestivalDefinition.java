package dev.saltupdater.core.festival;

/**
 * Immutable metadata definition for a single built-in festival easter egg.
 */
public record FestivalDefinition(
        String festivalId,
        String chineseName,
        String englishName,
        DateType dateType,
        Category category,
        int month,
        int dayOrNth,
        int dayOfWeekIso,
        String ruleDisplayText,
        String shortIntro,
        String greetingTitle,
        String greetingBody,
        String visualThemeId,
        String animationThemeId,
        String visualSummary,
        boolean enabled
) {
    /** Backward-compatible 15-arg constructor defaulting shortIntro to greetingBody. */
    public FestivalDefinition(
            String festivalId,
            String chineseName,
            String englishName,
            DateType dateType,
            Category category,
            int month,
            int dayOrNth,
            int dayOfWeekIso,
            String ruleDisplayText,
            String greetingTitle,
            String greetingBody,
            String visualThemeId,
            String animationThemeId,
            String visualSummary,
            boolean enabled
    ) {
        this(festivalId, chineseName, englishName, dateType, category,
                month, dayOrNth, dayOfWeekIso, ruleDisplayText,
                greetingBody, greetingTitle, greetingBody,
                visualThemeId, animationThemeId, visualSummary, enabled);
    }
    public enum DateType {
        GREGORIAN("公历"),
        LUNAR("农历"),
        LUNAR_YEAR_EVE("农历除夕"),
        LUNAR_SMALL_YEAR("农历小年"),
        SOLAR_TERM_QINGMING("节气清明"),
        RULE_BASED("规则日期");

        public final String label;

        DateType(String label) {
            this.label = label;
        }
    }

    public enum Category {
        CHINESE_TRADITIONAL("中国传统节日"),
        CHINESE_MODERN("中国现代纪念日"),
        INTERNATIONAL("国际及生活类节日");

        public final String label;

        Category(String label) {
            this.label = label;
        }
    }

    /** Deduplication key for once-per-year persistence: {@code festivalId:year}. */
    public String dedupKey(int year) {
        return festivalId + ":" + year;
    }

    /**
     * All offline 16:9 WebP illustration resource paths belonging to this festival.
     * Dual-artwork festivals ({@code spring_festival} and {@code mid_autumn}) return both
     * equal-priority variants ({@code _1.webp}, {@code _2.webp}); single-artwork festivals
     * return a 1-element list.
     */
    public java.util.List<String> artworkResourcePaths() {
        return switch (festivalId) {
            case "spring_festival" -> java.util.List.of(
                    "/dev/saltupdater/festivals/spring_festival_1.webp",
                    "/dev/saltupdater/festivals/spring_festival_2.webp"
            );
            case "mid_autumn" -> java.util.List.of(
                    "/dev/saltupdater/festivals/mid_autumn_1.webp",
                    "/dev/saltupdater/festivals/mid_autumn_2.webp"
            );
            default -> java.util.List.of("/dev/saltupdater/festivals/" + festivalId + ".webp");
        };
    }

    /** Returns {@code true} if this festival has multiple artwork variants eligible for random display. */
    public boolean hasMultipleArtworks() {
        return artworkResourcePaths().size() > 1;
    }

    /**
     * Deterministic primary classpath resource path for this festival's illustration
     * (used for stable catalog thumbnails and default lookup).
     */
    public String artworkResourcePath() {
        return artworkResourcePaths().get(0);
    }

    /**
     * Selects an illustration resource path for a single greeting-card presentation.
     * Dual-artwork festivals choose uniformly at random across both variants; single-artwork
     * festivals always return their sole artwork path.
     */
    public String selectArtworkResourcePath(java.util.Random random) {
        java.util.List<String> paths = artworkResourcePaths();
        if (paths.size() <= 1) {
            return paths.get(0);
        }
        int idx = (random != null ? random : java.util.concurrent.ThreadLocalRandom.current())
                .nextInt(paths.size());
        return paths.get(idx);
    }

    /**
     * Returns fallback artwork paths (all variants other than {@code primaryPath}) so the loader
     * automatically falls back to the alternate image if the chosen resource fails to load.
     */
    public java.util.List<String> fallbackArtworkResourcePaths(String primaryPath) {
        java.util.List<String> paths = artworkResourcePaths();
        if (paths.size() <= 1) {
            return java.util.List.of();
        }
        java.util.List<String> fallbacks = new java.util.ArrayList<>(paths.size() - 1);
        for (String candidate : paths) {
            if (!candidate.equals(primaryPath)) {
                fallbacks.add(candidate);
            }
        }
        return java.util.List.copyOf(fallbacks);
    }
}
