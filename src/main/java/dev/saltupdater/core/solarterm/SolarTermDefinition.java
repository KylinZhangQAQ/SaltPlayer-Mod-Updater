package dev.saltupdater.core.solarterm;

/**
 * Immutable metadata definition for one of the 24 traditional Chinese Solar Terms (二十四节气).
 */
public record SolarTermDefinition(
        String solarTermId,
        String chineseName,
        String englishName,
        Season season,
        int solarLongitudeDeg,
        int approxMonth,
        int approxDay,
        String shortIntro,
        String greetingTitle,
        String greetingBody,
        String visualThemeId,
        String animationThemeId,
        boolean enabled
) {
    public enum Season {
        SPRING("春季", "solar_spring"),
        SUMMER("夏季", "solar_summer"),
        AUTUMN("秋季", "solar_autumn"),
        WINTER("冬季", "solar_winter");

        public final String label;
        public final String paletteId;

        Season(String label, String paletteId) {
            this.label = label;
            this.paletteId = paletteId;
        }
    }

    /** Deduplication key for once-per-year persistence: {@code solarTermId:year}. */
    public String dedupKey(int year) {
        return solarTermId + ":" + year;
    }

    /** Offline 16:9 WebP artwork resource path: {@code /dev/saltupdater/solarterms/<solarTermId>.webp}. */
    public String artworkResourcePath() {
        return "/dev/saltupdater/solarterms/" + solarTermId + ".webp";
    }

    public String ruleDisplayText() {
        return "太阳黄经 " + solarLongitudeDeg + "°（北京时间）";
    }
}
