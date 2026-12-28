package dev.saltupdater.core.solarterm;

import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Complete registry of all 24 traditional Chinese Solar Terms (二十四节气) in
 * canonical seasonal order (立春 -> 大寒), paired with astronomical Beijing-time
 * matching via {@link SolarTermCalculator}.
 */
public final class SolarTermCatalog {
    private static final List<SolarTermDefinition> ALL = List.of(
            // === 春季（6 个） ===
            new SolarTermDefinition(
                    "lichun", "立春", "Start of Spring",
                    SolarTermDefinition.Season.SPRING, 315, 2, 4,
                    "二十四节气之首，东风解冻，万物复苏，春意自此萌动。",
                    "立春 · 万物启新",
                    "东风解冻，春信初至。愿崭新的旋律伴你迎接温暖明朗的新一季。",
                    "solar_spring", "sunlit_motes", true
            ),
            new SolarTermDefinition(
                    "yushui", "雨水", "Rain Water",
                    SolarTermDefinition.Season.SPRING, 330, 2, 19,
                    "气温回暖，冰雪融化，春雨渐润大地，草木萌芽。",
                    "雨水 · 润物无声",
                    "好雨知时节，清音润心田。愿此刻的歌声如春雨般温柔清澈。",
                    "solar_spring", "water_shimmer", true
            ),
            new SolarTermDefinition(
                    "jingzhe", "惊蛰", "Awakening of Insects",
                    SolarTermDefinition.Season.SPRING, 345, 3, 5,
                    "春雷始鸣，惊醒蛰伏于地下的生灵，仲春时节由此开启。",
                    "惊蛰 · 春雷启韵",
                    "春雷微动，万象生机。戴上耳机，听见世界苏醒的轻快节拍。",
                    "solar_spring", "sunlit_motes", true
            ),
            new SolarTermDefinition(
                    "chunfen", "春分", "Spring Equinox",
                    SolarTermDefinition.Season.SPRING, 0, 3, 20,
                    "太阳直射赤道，昼夜平分，春色正浓，风暖花开。",
                    "春分 · 昼夜均分",
                    "昼夜平分，春色恰好。愿你的每一段时光都从容平衡、舒展明快。",
                    "solar_spring", "sunlit_motes", true
            ),
            new SolarTermDefinition(
                    "qingming", "清明", "Pure Brightness",
                    SolarTermDefinition.Season.SPRING, 15, 4, 5,
                    "天清地明，草木吐翠，既是踏青赏春之时，亦寄遥思怀远之情。",
                    "清明 · 天清景明",
                    "春风拂柳，天地清明。愿轻柔舒缓的乐曲陪你度过宁静安然的春日。",
                    "solar_spring", "water_shimmer", true
            ),
            new SolarTermDefinition(
                    "guyu", "谷雨", "Grain Rain",
                    SolarTermDefinition.Season.SPRING, 30, 4, 20,
                    "春季最后一个节气，雨生百谷，牡丹吐蕊，暮春清润。",
                    "谷雨 · 雨生百谷",
                    "细雨滋润新芽，清音涤荡浮尘。愿你收获满怀清朗与安宁。",
                    "solar_spring", "water_shimmer", true
            ),

            // === 夏季（6 个） ===
            new SolarTermDefinition(
                    "lixia", "立夏", "Start of Summer",
                    SolarTermDefinition.Season.SUMMER, 45, 5, 5,
                    "告别暮春，初夏来临，日照渐长，万物繁茂生长。",
                    "立夏 · 初夏晴朗",
                    "绿树阴浓夏日长，愿清澈明亮的旋律为你的初夏添一抹微风。",
                    "solar_summer", "sunlit_motes", true
            ),
            new SolarTermDefinition(
                    "xiaoman", "小满", "Grain Buds",
                    SolarTermDefinition.Season.SUMMER, 60, 5, 21,
                    "夏熟作物籽粒渐满而未全熟，盈而不满，蕴含恰如其分的东方智慧。",
                    "小满 · 恰得其乐",
                    "花未全开月未圆，小满胜万全。愿你在好歌中享受刚刚好的惬意。",
                    "solar_summer", "sunlit_motes", true
            ),
            new SolarTermDefinition(
                    "mangzhong", "芒种", "Grain in Ear",
                    SolarTermDefinition.Season.SUMMER, 75, 6, 6,
                    "有芒麦熟可收，晚谷待种，仲夏农忙，梅子初黄。",
                    "芒种 · 耕耘有声",
                    "有收有种，步履不停。愿动人节拍陪伴你每一次专注与收获。",
                    "solar_summer", "water_shimmer", true
            ),
            new SolarTermDefinition(
                    "xiazhi", "夏至", "Summer Solstice",
                    SolarTermDefinition.Season.SUMMER, 90, 6, 21,
                    "北半球白昼最长的一天，盛夏将至，蝉鸣渐起。",
                    "夏至 · 白昼悠长",
                    "漫长白昼里，让清爽通透的音符为你拂去暑意、点亮盛夏。",
                    "solar_summer", "sunlit_motes", true
            ),
            new SolarTermDefinition(
                    "xiaoshu", "小暑", "Minor Heat",
                    SolarTermDefinition.Season.SUMMER, 105, 7, 7,
                    "暑气渐盛，荷风送香，夜晚萤火微明，入伏时节将近。",
                    "小暑 · 荷风送凉",
                    "温风至，蝉始鸣。泡一杯冷饮，在清凉乐章中安享盛夏时光。",
                    "solar_summer", "water_shimmer", true
            ),
            new SolarTermDefinition(
                    "dashu", "大暑", "Major Heat",
                    SolarTermDefinition.Season.SUMMER, 120, 7, 23,
                    "一年中最炎热的节气，万物盛极，夏夜繁星璀璨。",
                    "大暑 · 盛夏清音",
                    "盛夏炽热，心静自凉。愿耳机里的清泉之声伴你悠然消暑。",
                    "solar_summer", "twinkling_stars", true
            ),

            // === 秋季（6 个） ===
            new SolarTermDefinition(
                    "liqiu", "立秋", "Start of Autumn",
                    SolarTermDefinition.Season.AUTUMN, 135, 8, 7,
                    "凉风初起，梧桐知秋，暑气渐退，天地转入清朗之季。",
                    "立秋 · 一叶知秋",
                    "云天收夏色，木叶动秋声。愿初秋的第一缕晚风与好歌一同抵达。",
                    "solar_autumn", "autumn_leaves", true
            ),
            new SolarTermDefinition(
                    "chushu", "处暑", "End of Heat",
                    SolarTermDefinition.Season.AUTUMN, 150, 8, 23,
                    "炎暑至此而止，天高云淡，早晚渐生清凉之意。",
                    "处暑 · 暑消风清",
                    "离离暑云散，袅袅凉风起。愿这份秋日舒爽伴你聆听每一首心头好。",
                    "solar_autumn", "autumn_leaves", true
            ),
            new SolarTermDefinition(
                    "bailu", "白露", "White Dew",
                    SolarTermDefinition.Season.AUTUMN, 165, 9, 7,
                    "昼夜温差拉大，清晨草木凝结晶莹露珠，仲秋渐深。",
                    "白露 · 清露微凉",
                    "露从今夜白，秋意渐浓。添一件薄衫，让温暖人声伴你入秋。",
                    "solar_autumn", "osmanthus_drift", true
            ),
            new SolarTermDefinition(
                    "qiufen", "秋分", "Autumn Equinox",
                    SolarTermDefinition.Season.AUTUMN, 180, 9, 23,
                    "太阳再度直射赤道，昼夜平分，丹桂飘香，五谷丰登。",
                    "秋分 · 桂香满城",
                    "金风送爽，平分秋色。愿丰收的喜悦与清雅的旋律常伴你左右。",
                    "solar_autumn", "osmanthus_drift", true
            ),
            new SolarTermDefinition(
                    "hanlu", "寒露", "Cold Dew",
                    SolarTermDefinition.Season.AUTUMN, 195, 10, 8,
                    "露气渐寒，枫叶渐红，菊花绽放，深秋景色渐入佳境。",
                    "寒露 · 红叶知寒",
                    "寒露凝霜色，秋山染微红。愿动人的旋律为你带来暖意与松弛。",
                    "solar_autumn", "autumn_leaves", true
            ),
            new SolarTermDefinition(
                    "shuangjiang", "霜降", "Frost's Descent",
                    SolarTermDefinition.Season.AUTUMN, 210, 10, 23,
                    "秋季最后一个节气，初霜降临，层林尽染，静候冬来。",
                    "霜降 · 霜叶映红",
                    "秋深露重，霜叶正红。愿你在静谧秋夜里听见最抚慰人心的声音。",
                    "solar_autumn", "autumn_leaves", true
            ),

            // === 冬季（6 个） ===
            new SolarTermDefinition(
                    "lidong", "立冬", "Start of Winter",
                    SolarTermDefinition.Season.WINTER, 225, 11, 7,
                    "冬季开启，万物收藏，朔风渐起，宜围炉听歌、蓄养身心。",
                    "立冬 · 岁寒添暖",
                    "秋尽冬来，万物收藏。愿一盏暖灯与几首好歌，陪你温柔入冬。",
                    "solar_winter", "gentle_snow", true
            ),
            new SolarTermDefinition(
                    "xiaoxue", "小雪", "Minor Snow",
                    SolarTermDefinition.Season.WINTER, 240, 11, 22,
                    "气温渐低，北方始见初雪，晴窗温茶，冬韵初显。",
                    "小雪 · 飞雪初临",
                    "晚来天欲雪，清音正相宜。愿轻盈的音符如初雪般落进心里。",
                    "solar_winter", "gentle_snow", true
            ),
            new SolarTermDefinition(
                    "daxue", "大雪", "Major Snow",
                    SolarTermDefinition.Season.WINTER, 255, 12, 7,
                    "仲冬时节，降雪增多，天地素净，静谧深沉。",
                    "大雪 · 素雪映窗",
                    "大雪纷飞时，屋内旋律暖。愿你在纯粹的音乐世界里自在安然。",
                    "solar_winter", "gentle_snow", true
            ),
            new SolarTermDefinition(
                    "dongzhi", "冬至", "Winter Solstice",
                    SolarTermDefinition.Season.WINTER, 270, 12, 21,
                    "北半球白昼最短、黑夜最长的一天，自此阳气始生，春归有期。",
                    "冬至 · 岁寒情暖",
                    "天时人事日相催，冬至阳生春又来。愿温暖旋律伴你度过安康佳节。",
                    "solar_winter", "gentle_snow", true
            ),
            new SolarTermDefinition(
                    "xiaohan", "小寒", "Minor Cold",
                    SolarTermDefinition.Season.WINTER, 285, 1, 5,
                    "腊月寒意渐深，梅花初绽，岁暮天寒而春意暗藏。",
                    "小寒 · 寒梅初绽",
                    "岁暮小寒，暗香浮动。愿清雅温暖的曲调驱散冬日寒意。",
                    "solar_winter", "gentle_snow", true
            ),
            new SolarTermDefinition(
                    "dahan", "大寒", "Major Cold",
                    SolarTermDefinition.Season.WINTER, 300, 1, 20,
                    "二十四节气之尾，寒极而暖生，静待立春轮回开启新岁。",
                    "大寒 · 静候春归",
                    "大寒岁尾，春信将近。愿好音乐陪你走过冬日终章，静待花开。",
                    "solar_winter", "gentle_snow", true
            )
    );

    private SolarTermCatalog() {
    }

    public static List<SolarTermDefinition> all() {
        return ALL;
    }

    public static List<SolarTermDefinition> bySeason(SolarTermDefinition.Season season) {
        if (season == null) return ALL;
        List<SolarTermDefinition> list = new ArrayList<>();
        for (SolarTermDefinition def : ALL) {
            if (def.season() == season) list.add(def);
        }
        return Collections.unmodifiableList(list);
    }

    public static SolarTermDefinition findById(String id) {
        if (id == null) return null;
        for (SolarTermDefinition def : ALL) {
            if (def.solarTermId().equals(id)) return def;
        }
        return null;
    }

    /** Matches all solar terms whose Beijing-time date equals {@code beijingDate}. */
    public static List<SolarTermDefinition> matchBeijingDate(LocalDate beijingDate) {
        if (beijingDate == null) return List.of();
        int year = beijingDate.getYear();
        List<SolarTermDefinition> hits = new ArrayList<>();
        for (SolarTermDefinition def : ALL) {
            if (!def.enabled()) continue;
            LocalDate d = SolarTermCalculator.beijingDateOf(year, def);
            if (beijingDate.equals(d)) {
                hits.add(def);
            }
        }
        return hits.isEmpty() ? List.of() : Collections.unmodifiableList(hits);
    }

    public static ZonedDateTime beijingDateTimeInYear(SolarTermDefinition def, int gregorianYear) {
        return SolarTermCalculator.beijingDateTimeOf(gregorianYear, def);
    }

    public static LocalDate dateInYear(SolarTermDefinition def, int gregorianYear) {
        return SolarTermCalculator.beijingDateOf(gregorianYear, def);
    }

    public static LocalDate nextOccurrence(SolarTermDefinition def, LocalDate beijingFromDate) {
        return SolarTermCalculator.nextOccurrence(def, beijingFromDate);
    }
}
