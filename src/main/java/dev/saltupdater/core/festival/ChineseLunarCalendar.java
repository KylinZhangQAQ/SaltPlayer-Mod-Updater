package dev.saltupdater.core.festival;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * Offline Chinese Lunar Calendar converter (1900–2100) backed by the authoritative
 * Hong Kong Observatory / Purple Mountain Observatory bit-packed 201-year table.
 *
 * <p>Bit layout per entry {@code LUNAR_INFO[year - 1900]}:
 * <ul>
 *   <li>Bits 0..3: leap month number (1..12), or 0 if no leap month in that lunar year</li>
 *   <li>Bits 4..15: month lengths for lunar months 12..1 (bit 15 = month 1, bit 4 = month 12;
 *       1 = 30 days, 0 = 29 days)</li>
 *   <li>Bit 16: leap month length (1 = 30 days, 0 = 29 days)</li>
 * </ul>
 * Base epoch: 1900-01-31 is Lunar 1900-01-01.</p>
 */
public final class ChineseLunarCalendar {
    public static final int MIN_YEAR = 1900;
    public static final int MAX_YEAR = 2100;
    private static final LocalDate BASE_GREGORIAN = LocalDate.of(1900, 1, 31);

    private static final int[] LUNAR_INFO = {
            0x04bd8, 0x04ae0, 0x0a570, 0x054d5, 0x0d260, 0x0d950, 0x16554, 0x056a0, 0x09ad0, 0x055d2, // 1900-1909
            0x04ae0, 0x0a5b6, 0x0a4d0, 0x0d250, 0x1d255, 0x0b540, 0x0d6a0, 0x0ada2, 0x095b0, 0x14977, // 1910-1919
            0x04970, 0x0a4b0, 0x0b4b5, 0x06a50, 0x06d40, 0x1ab54, 0x02b60, 0x09570, 0x052f2, 0x04970, // 1920-1929
            0x06566, 0x0d4a0, 0x0ea50, 0x06e95, 0x05ad0, 0x02b60, 0x186e3, 0x092e0, 0x1c8d7, 0x0c950, // 1930-1939
            0x0d4a0, 0x1d8a6, 0x0b550, 0x056a0, 0x1a5b4, 0x025d0, 0x092d0, 0x0d2b2, 0x0a950, 0x0b557, // 1940-1949
            0x06ca0, 0x0b550, 0x15355, 0x04da0, 0x0a5b0, 0x14573, 0x052b0, 0x0a9a8, 0x0e950, 0x06aa0, // 1950-1959
            0x0aea6, 0x0ab50, 0x04b60, 0x0aae4, 0x0a570, 0x05260, 0x0f263, 0x0d950, 0x05b57, 0x056a0, // 1960-1969
            0x096d0, 0x04dd5, 0x04ad0, 0x0a4d0, 0x0d4d4, 0x0d250, 0x0d558, 0x0b540, 0x0b6a0, 0x195a6, // 1970-1979
            0x095b0, 0x049b0, 0x0a974, 0x0a4b0, 0x0b27a, 0x06a50, 0x06d40, 0x0af46, 0x0ab60, 0x09570, // 1980-1989
            0x04af5, 0x04970, 0x064b0, 0x074a3, 0x0ea50, 0x06b58, 0x05ac0, 0x0ab60, 0x096d5, 0x092e0, // 1990-1999
            0x0c960, 0x0d954, 0x0d4a0, 0x0da50, 0x07552, 0x056a0, 0x0abb7, 0x025d0, 0x092d0, 0x0cab5, // 2000-2009
            0x0a950, 0x0b4a0, 0x0baa4, 0x0ad50, 0x055d9, 0x04ba0, 0x0a5b0, 0x15176, 0x052b0, 0x0a930, // 2010-2019
            0x07954, 0x06aa0, 0x0ad50, 0x05b52, 0x04b60, 0x0a6e6, 0x0a4e0, 0x0d260, 0x0ea65, 0x0d530, // 2020-2029
            0x05aa0, 0x076a3, 0x096d0, 0x04afb, 0x04ad0, 0x0a4d0, 0x1d0b6, 0x0d250, 0x0d520, 0x0dd45, // 2030-2039
            0x0b5a0, 0x056d0, 0x055b2, 0x049b0, 0x0a577, 0x0a4b0, 0x0aa50, 0x1b255, 0x06d20, 0x0ada0, // 2040-2049
            0x14b63, 0x09370, 0x049f8, 0x04970, 0x064b0, 0x168a6, 0x0ea50, 0x06b20, 0x1a6c4, 0x0aae0, // 2050-2059
            0x0a2e0, 0x0d2e3, 0x0c960, 0x0d557, 0x0d4a0, 0x0da50, 0x05d55, 0x056a0, 0x0a6d0, 0x055d4, // 2060-2069
            0x052d0, 0x0a9b8, 0x0a950, 0x0b4a0, 0x0b6a6, 0x0ad50, 0x055a0, 0x0aba4, 0x0a5b0, 0x052b0, // 2070-2079
            0x0b273, 0x06930, 0x07337, 0x06aa0, 0x0ad50, 0x14b55, 0x04b60, 0x0a570, 0x054e4, 0x0d160, // 2080-2089
            0x0e968, 0x0d520, 0x0daa0, 0x16aa6, 0x056d0, 0x04ae0, 0x0a9d4, 0x0a2d0, 0x0d150, 0x0f252, // 2090-2099
            0x0d520                                                                                    // 2100
    };

    public record LunarDate(int year, int month, int day, boolean leapMonth) {
        public String displayText() {
            String[] months = {"", "正", "二", "三", "四", "五", "六", "七", "八", "九", "十", "冬", "腊"};
            String[] days = {
                    "", "初一", "初二", "初三", "初四", "初五", "初六", "初七", "初八", "初九", "初十",
                    "十一", "十二", "十三", "十四", "十五", "十六", "十七", "十八", "十九", "二十",
                    "廿一", "廿二", "廿三", "廿四", "廿五", "廿六", "廿七", "廿八", "廿九", "三十"
            };
            String m = (month >= 1 && month <= 12) ? months[month] : String.valueOf(month);
            String d = (day >= 1 && day <= 30) ? days[day] : String.valueOf(day);
            return "农历" + (leapMonth ? "闰" : "") + m + "月" + d;
        }
    }

    private ChineseLunarCalendar() {
    }

    /** Returns the leap month (1..12) of the given lunar year, or 0 if none. */
    public static int leapMonth(int lunarYear) {
        if (lunarYear < MIN_YEAR || lunarYear > MAX_YEAR) return 0;
        return LUNAR_INFO[lunarYear - MIN_YEAR] & 0x0f;
    }

    /** Returns the number of days in the leap month of the given lunar year, or 0 if none. */
    public static int leapMonthDays(int lunarYear) {
        if (leapMonth(lunarYear) == 0) return 0;
        return (LUNAR_INFO[lunarYear - MIN_YEAR] & 0x10000) != 0 ? 30 : 29;
    }

    /** Returns the number of days (29 or 30) in regular lunar month 1..12. */
    public static int monthDays(int lunarYear, int lunarMonth) {
        if (lunarYear < MIN_YEAR || lunarYear > MAX_YEAR || lunarMonth < 1 || lunarMonth > 12) {
            return 0;
        }
        return (LUNAR_INFO[lunarYear - MIN_YEAR] & (0x10000 >> lunarMonth)) != 0 ? 30 : 29;
    }

    /** Returns total days in the given lunar year. */
    public static int yearDays(int lunarYear) {
        int sum = 348; // 12 * 29
        int info = LUNAR_INFO[lunarYear - MIN_YEAR];
        for (int mask = 0x8000; mask > 0x08; mask >>= 1) {
            if ((info & mask) != 0) sum += 1;
        }
        return sum + leapMonthDays(lunarYear);
    }

    /** Converts a Gregorian {@link LocalDate} (1900-01-31..2100-12-31) to its Chinese {@link LunarDate}. */
    public static LunarDate fromGregorian(LocalDate date) {
        if (date == null || date.isBefore(BASE_GREGORIAN) || date.getYear() > MAX_YEAR) {
            return null;
        }
        long offset = ChronoUnit.DAYS.between(BASE_GREGORIAN, date);

        int lunarYear = MIN_YEAR;
        int daysInYear;
        while (lunarYear <= MAX_YEAR) {
            daysInYear = yearDays(lunarYear);
            if (offset < daysInYear) {
                break;
            }
            offset -= daysInYear;
            lunarYear++;
        }
        if (lunarYear > MAX_YEAR) {
            return null;
        }

        int leap = leapMonth(lunarYear);
        boolean isLeap = false;
        int lunarMonth = 1;
        int daysInMonth;

        while (lunarMonth <= 12) {
            if (isLeap) {
                daysInMonth = leapMonthDays(lunarYear);
            } else {
                daysInMonth = monthDays(lunarYear, lunarMonth);
            }
            if (offset < daysInMonth) {
                break;
            }
            offset -= daysInMonth;
            if (leap > 0 && lunarMonth == leap && !isLeap) {
                isLeap = true;
            } else {
                if (isLeap) {
                    isLeap = false;
                }
                lunarMonth++;
            }
        }

        int lunarDay = (int) offset + 1;
        return new LunarDate(lunarYear, lunarMonth, lunarDay, isLeap);
    }

    /** Returns true if {@code date} is Chinese New Year's Eve (除夕: the last day of regular lunar month 12). */
    public static boolean isLunarNewYearsEve(LocalDate date) {
        LunarDate lunar = fromGregorian(date);
        if (lunar == null || lunar.leapMonth() || lunar.month() != 12) {
            return false;
        }
        int lastDay = monthDays(lunar.year(), 12);
        return lastDay > 0 && lunar.day() == lastDay;
    }

    /** Returns the Gregorian date of Chinese New Year's Eve (除夕) for the given lunar year (month 12 last day). */
    public static LocalDate lunarNewYearsEveOfLunarYear(int lunarYear) {
        int lastDay = monthDays(lunarYear, 12);
        if (lastDay <= 0) return null;
        return toGregorian(lunarYear, 12, lastDay, false);
    }

    /** Converts a non-leap (or leap) Chinese lunar date to its Gregorian {@link LocalDate}. */
    public static LocalDate toGregorian(int lunarYear, int lunarMonth, int lunarDay, boolean leapMonth) {
        if (lunarYear < MIN_YEAR || lunarYear > MAX_YEAR || lunarMonth < 1 || lunarMonth > 12 || lunarDay < 1) {
            return null;
        }
        int leap = leapMonth(lunarYear);
        if (leapMonth && leap != lunarMonth) {
            return null;
        }
        int maxDays = leapMonth ? leapMonthDays(lunarYear) : monthDays(lunarYear, lunarMonth);
        if (lunarDay > maxDays) {
            return null;
        }

        long offset = 0;
        for (int y = MIN_YEAR; y < lunarYear; y++) {
            offset += yearDays(y);
        }
        for (int m = 1; m < lunarMonth; m++) {
            offset += monthDays(lunarYear, m);
            if (leap == m) {
                offset += leapMonthDays(lunarYear);
            }
        }
        if (leapMonth) {
            offset += monthDays(lunarYear, lunarMonth);
        }
        offset += (lunarDay - 1);
        return BASE_GREGORIAN.plusDays(offset);
    }
}
