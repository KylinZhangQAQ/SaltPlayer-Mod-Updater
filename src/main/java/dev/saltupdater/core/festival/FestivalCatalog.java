package dev.saltupdater.core.festival;

import dev.saltupdater.core.Settings;
import dev.saltupdater.core.solarterm.SolarTermCalculator;
import dev.saltupdater.core.solarterm.SolarTermCatalog;
import dev.saltupdater.core.solarterm.SolarTermDefinition;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Centralized registry and pure date-matching engine for all 35 built-in festivals
 * (14 Chinese traditional + 10 Chinese modern/commemorative + 11 international &amp; lifestyle).
 *
 * <p>Preserves all original 15 festival IDs and date rules unchanged while adding
 * dynamic Chinese New Year's Eve (除夕: actual 29th or 30th day of lunar month 12),
 * configurable North/South Small Year (小年: lunar 12/23 or 12/24), and astronomical
 * Qingming Festival (清明节 via solar longitude 15&deg;).</p>
 */
public final class FestivalCatalog {
    private static final List<FestivalDefinition> ALL = List.of(
            // =====================================================================
            // === A. 中国传统节日（14 个：原有 6 个 + 新增 8 个） ===
            // =====================================================================
            new FestivalDefinition(
                    "spring_festival", "春节", "Spring Festival",
                    FestivalDefinition.DateType.LUNAR, FestivalDefinition.Category.CHINESE_TRADITIONAL,
                    1, 1, 0,
                    "农历正月初一",
                    "岁首启新，贴春联、放爆竹、拜年贺岁，寄托阖家团圆与新春祈愿。",
                    "新春快乐 · 万事顺遂",
                    "愿新的一年里，旋律常伴左右，所行皆坦途，所愿皆成真。",
                    "spring_festival", "fireworks_lantern",
                    "红灯笼、春联、烟花粒子与金色祥纹",
                    true
            ),
            new FestivalDefinition(
                    "lantern_festival", "元宵节", "Lantern Festival",
                    FestivalDefinition.DateType.LUNAR, FestivalDefinition.Category.CHINESE_TRADITIONAL,
                    1, 15, 0,
                    "农历正月十五",
                    "新年首个满月之夜，赏花灯、猜灯谜、食元宵，圆满收尾新春佳节。",
                    "元宵佳节 · 花好月圆",
                    "灯火映良宵，汤圆寄团圆。愿此刻的歌声温暖每一个夜晚。",
                    "lantern_festival", "floating_lanterns",
                    "暖色花灯、红灯笼与灯谜纸签",
                    true
            ),
            new FestivalDefinition(
                    "longtaitou", "二月二·龙抬头", "Longtaitou Festival",
                    FestivalDefinition.DateType.LUNAR, FestivalDefinition.Category.CHINESE_TRADITIONAL,
                    2, 2, 0,
                    "农历二月初二",
                    "仲春卯月之始，民间称春耕节，祈愿风调雨顺、鸿运启程。",
                    "二月二龙抬头 · 鸿运当头",
                    "春风拂暖，万物昂扬。愿你在昂扬清亮的节拍中开启顺意好时光。",
                    "festival_spring_gold", "sunlit_motes",
                    "仲春祥云、金龙昂首与春意暖光",
                    true
            ),
            new FestivalDefinition(
                    "qingming_festival", "清明节", "Qingming Festival",
                    FestivalDefinition.DateType.SOLAR_TERM_QINGMING, FestivalDefinition.Category.CHINESE_TRADITIONAL,
                    4, 5, 0,
                    "公历 4 月 4–6 日（太阳黄经 15°）",
                    "兼具节气与节日之义，慎终追远祭扫先人，亦踏青赏春亲近自然。",
                    "清明时节 · 缅怀与踏青",
                    "天清景明，草木葱茏。寄一份遥思，也愿春日微风与轻柔乐曲伴你安然前行。",
                    "solar_spring", "water_shimmer",
                    "柳枝新绿、烟雨江南与清朗春色",
                    true
            ),
            new FestivalDefinition(
                    "dragon_boat", "端午节", "Dragon Boat Festival",
                    FestivalDefinition.DateType.LUNAR, FestivalDefinition.Category.CHINESE_TRADITIONAL,
                    5, 5, 0,
                    "农历五月初五",
                    "仲夏登高顺阳，赛龙舟、悬艾草、包粽子，缅怀先贤并祈求安康。",
                    "端午安康 · 粽叶飘香",
                    "艾草青青，龙舟竞渡。愿你在清朗旋律中享受惬意安康的假日。",
                    "dragon_boat", "gentle_wave",
                    "碧波龙舟、翠绿粽子与清雅艾草",
                    true
            ),
            new FestivalDefinition(
                    "qixi", "七夕节", "Qixi Festival",
                    FestivalDefinition.DateType.LUNAR, FestivalDefinition.Category.CHINESE_TRADITIONAL,
                    7, 7, 0,
                    "农历七月初七",
                    "源自牛郎织女鹊桥相会的浪漫传说，亦称乞巧节，寄托深情与巧思。",
                    "七夕今宵 · 星河鹊桥",
                    "银汉迢迢，星光如歌。愿每一段温柔旋律都能抵达心意所向。",
                    "qixi", "starry_shimmer",
                    "浪漫星空、鹊桥剪影与流光星河",
                    true
            ),
            new FestivalDefinition(
                    "zhongyuan_festival", "中元节", "Zhongyuan Festival",
                    FestivalDefinition.DateType.LUNAR, FestivalDefinition.Category.CHINESE_TRADITIONAL,
                    7, 15, 0,
                    "农历七月十五",
                    "传统祭祖追思之日，民间有放河灯、祈平安、敬先人的习俗。",
                    "中元寄思 · 河灯祈安",
                    "秋夜微凉，河灯点点。怀念过往，珍惜当下，愿岁月安稳、心境澄明。",
                    "festival_lantern_night", "lantern_festival",
                    "静谧秋夜、水面河灯与柔和星光",
                    true
            ),
            new FestivalDefinition(
                    "mid_autumn", "中秋节", "Mid-Autumn Festival",
                    FestivalDefinition.DateType.LUNAR, FestivalDefinition.Category.CHINESE_TRADITIONAL,
                    8, 15, 0,
                    "农历八月十五",
                    "仲秋月圆之夜，赏明月、品月饼、饮桂花酒，共叙思亲与团圆。",
                    "中秋快乐 · 但愿人长久",
                    "明月照清宵，桂香伴清音。愿阖家团圆，万事圆满顺心。",
                    "mid_autumn", "moon_cloud_stars",
                    "皎洁圆月、玉兔剪影、飘落桂花与微动星云",
                    true
            ),
            new FestivalDefinition(
                    "double_ninth", "重阳节", "Double Ninth Festival",
                    FestivalDefinition.DateType.LUNAR, FestivalDefinition.Category.CHINESE_TRADITIONAL,
                    9, 9, 0,
                    "农历九月初九",
                    "双九重阳，登高望远、赏菊插茱萸，传承敬老祈寿的传统美德。",
                    "岁岁重阳 · 登高安康",
                    "秋高气爽，金菊吐芳。愿时光温柔以待，岁岁常安康。",
                    "double_ninth", "autumn_breeze",
                    "金秋菊花、暖阳远山与登高意境",
                    true
            ),
            new FestivalDefinition(
                    "hanyi_festival", "寒衣节", "Hanyi Festival",
                    FestivalDefinition.DateType.LUNAR, FestivalDefinition.Category.CHINESE_TRADITIONAL,
                    10, 1, 0,
                    "农历十月初一",
                    "孟冬时节天气转寒，民间送寒衣寄托哀思，亦提醒生者添衣御寒。",
                    "十月寒衣 · 慎终追远",
                    "孟冬初寒，添衣保暖。怀一份深沉思念，也愿温暖旋律常伴冬日。",
                    "festival_winter_dusk", "autumn_leaves",
                    "初冬暮色、素雅秋叶与静谧微光",
                    true
            ),
            new FestivalDefinition(
                    "xiayuan_festival", "下元节", "Xiayuan Festival",
                    FestivalDefinition.DateType.LUNAR, FestivalDefinition.Category.CHINESE_TRADITIONAL,
                    10, 15, 0,
                    "农历十月十五",
                    "传统三元节之一，古称水官诞辰，民间祭祖祈福、企盼岁末安宁。",
                    "下元佳期 · 祈福纳安",
                    "水官解厄，岁末祈安。愿这一季平稳顺遂，好歌常伴左右。",
                    "festival_lantern_night", "water_shimmer",
                    "冬月清辉、静水微光与祈福意境",
                    true
            ),
            new FestivalDefinition(
                    "laba_festival", "腊八节", "Laba Festival",
                    FestivalDefinition.DateType.LUNAR, FestivalDefinition.Category.CHINESE_TRADITIONAL,
                    12, 8, 0,
                    "农历腊月初八",
                    "腊月祭祀丰收的传统节日，熬腊八粥、腌腊八蒜，拉开迎春序幕。",
                    "腊八安康 · 诸事“粥”全",
                    "过了腊八就是年。一碗热粥暖寒冬，愿好音乐为你带来满心暖意。",
                    "festival_warm_amber", "gentle_snow",
                    "暖冬腊八粥、梅枝初雪与温馨灯火",
                    true
            ),
            new FestivalDefinition(
                    "small_year", "小年", "Little New Year",
                    FestivalDefinition.DateType.LUNAR_SMALL_YEAR, FestivalDefinition.Category.CHINESE_TRADITIONAL,
                    12, 24, 0,
                    "农历腊月二十三或二十四（可在设置中选择南北小年）",
                    "祭灶扫尘、剪窗花备年货，南北日期各异，同迎新春临近。",
                    "小年纳福 · 辞旧迎新",
                    "扫尘迎春，灶糖飘香。新春的脚步已近，愿欢乐旋律提前点亮年味。",
                    "festival_festive_red", "spring_festival",
                    "红窗花、灶糖暖光与迎春喜气",
                    true
            ),
            new FestivalDefinition(
                    "lunar_new_years_eve", "除夕", "Chinese New Year's Eve",
                    FestivalDefinition.DateType.LUNAR_YEAR_EVE, FestivalDefinition.Category.CHINESE_TRADITIONAL,
                    12, 30, 0,
                    "农历腊月最后一天（腊月二十九或三十）",
                    "岁末最后一天，阖家吃年夜饭、守岁辞旧，满怀憧憬迎接新年。",
                    "除夕团圆 · 岁岁平安",
                    "旧岁将辞，万家灯火映团圆。愿今夜歌声温暖相守，共迎崭新一年。",
                    "festival_festive_red", "spring_festival",
                    "守岁灯火、团圆烟花与除夕暖红",
                    true
            ),

            // =====================================================================
            // === B. 中国现代纪念日（10 个：原有 4 个 + 新增 6 个） ===
            // =====================================================================
            new FestivalDefinition(
                    "new_year", "元旦", "New Year's Day",
                    FestivalDefinition.DateType.GREGORIAN, FestivalDefinition.Category.CHINESE_MODERN,
                    1, 1, 0,
                    "公历 1 月 1 日",
                    "公历新年的第一天，象征万象更新，开启全新一年的序章。",
                    "元旦快乐 · 焕新启程",
                    "新年的第一缕晨光已至，愿好歌与好运一路相随，开启精彩新篇。",
                    "new_year", "new_year_fireworks",
                    "新年烟花绽放、金色年份数字与彩带",
                    true
            ),
            new FestivalDefinition(
                    "womens_day", "妇女节", "International Women's Day",
                    FestivalDefinition.DateType.GREGORIAN, FestivalDefinition.Category.CHINESE_MODERN,
                    3, 8, 0,
                    "公历 3 月 8 日",
                    "致敬女性在社会与生活中的独立风采与温柔力量。",
                    "妇女节快乐 · 致敬她力量",
                    "愿每一位女性都能自由绽放、自在如风，在热爱的旋律中闪闪发光。",
                    "festival_rose_bloom", "sunlit_motes",
                    "春日花束、柔粉暖光与优雅气质",
                    true
            ),
            new FestivalDefinition(
                    "arbor_day", "植树节", "Arbor Day",
                    FestivalDefinition.DateType.GREGORIAN, FestivalDefinition.Category.CHINESE_MODERN,
                    3, 12, 0,
                    "公历 3 月 12 日",
                    "倡导植树造林与生态保护，为春日大地增添一抹盎然绿意。",
                    "植树节 · 播撒绿意",
                    "种下一抹新绿，收获满园春风。愿清新自然的曲调让心情生机盎然。",
                    "solar_spring", "sunlit_motes",
                    "嫩绿新芽、春日林荫与清新自然",
                    true
            ),
            new FestivalDefinition(
                    "labor_day", "劳动节", "Labor Day",
                    FestivalDefinition.DateType.GREGORIAN, FestivalDefinition.Category.CHINESE_MODERN,
                    5, 1, 0,
                    "公历 5 月 1 日",
                    "国际劳动者共同的节日，礼赞辛勤付出，也提醒人们适时休憩。",
                    "劳动节快乐 · 致敬每一份热爱",
                    "忙碌之余别忘了放慢脚步，戴上耳机，在春日阳光里好好犒劳自己。",
                    "labor_day", "sunshine_glow",
                    "春日鲜花、温暖阳光与清新绿意",
                    true
            ),
            new FestivalDefinition(
                    "youth_day", "青年节", "Youth Day",
                    FestivalDefinition.DateType.GREGORIAN, FestivalDefinition.Category.CHINESE_MODERN,
                    5, 4, 0,
                    "公历 5 月 4 日",
                    "纪念五四运动，弘扬爱国、进步、探索与朝气蓬勃的青春精神。",
                    "五四青年节 · 步履不停",
                    "青春无关年龄，在于永远炽热与好奇。愿热血与梦想在音乐中长燃。",
                    "solar_summer", "sunlit_motes",
                    "晴空朝霞、青春跃动与明朗晴光",
                    true
            ),
            new FestivalDefinition(
                    "childrens_day", "儿童节", "Children's Day",
                    FestivalDefinition.DateType.GREGORIAN, FestivalDefinition.Category.CHINESE_MODERN,
                    6, 1, 0,
                    "公历 6 月 1 日",
                    "关爱少年儿童健康成长，也唤起每个人心中纯粹的童真与欢笑。",
                    "儿童节快乐 · 永葆童心",
                    "愿你永远保有好奇与热忱，听见世界最纯粹动听的声音。",
                    "childrens_day", "floating_balloons",
                    "漂浮彩色气球、缤纷彩虹与童趣星星",
                    true
            ),
            new FestivalDefinition(
                    "army_day", "建军节", "Army Day",
                    FestivalDefinition.DateType.GREGORIAN, FestivalDefinition.Category.CHINESE_MODERN,
                    8, 1, 0,
                    "公历 8 月 1 日",
                    "纪念人民军队诞生，致敬坚守岗位、守护家国安宁的军人。",
                    "八一建军节 · 致敬守护者",
                    "山河无恙，岁月静好。向所有默默守护万家灯火的人致以崇高敬意。",
                    "festival_festive_red", "sunlit_motes",
                    "庄重红金、礼赞星光与盛夏晴空",
                    true
            ),
            new FestivalDefinition(
                    "teachers_day", "教师节", "Teachers' Day",
                    FestivalDefinition.DateType.GREGORIAN, FestivalDefinition.Category.CHINESE_MODERN,
                    9, 10, 0,
                    "公历 9 月 10 日",
                    "尊师重教的专属节日，感恩传道授业解惑的每一位良师。",
                    "教师节快乐 · 感念师恩",
                    "桃李不言，下自成蹊。向每一位传道授业、点亮灯火的引路人致谢。",
                    "festival_warm_amber", "osmanthus_drift",
                    "金秋书卷、暖色烛光与桂花清香",
                    true
            ),
            new FestivalDefinition(
                    "national_day", "国庆节", "National Day",
                    FestivalDefinition.DateType.GREGORIAN, FestivalDefinition.Category.CHINESE_MODERN,
                    10, 1, 0,
                    "公历 10 月 1 日",
                    "金秋十月共庆祖国华诞，欢度秋高气爽的盛大假日。",
                    "国庆快乐 · 盛世华章",
                    "山河锦绣，国泰民安。祝你假期愉快，在好音乐中尽享金秋时光。",
                    "national_day", "festive_fireworks",
                    "飘扬红旗、礼花烟花与金色五星元素",
                    true
            ),
            new FestivalDefinition(
                    "national_memorial_day", "国家公祭日", "National Memorial Day",
                    FestivalDefinition.DateType.GREGORIAN, FestivalDefinition.Category.CHINESE_MODERN,
                    12, 13, 0,
                    "公历 12 月 13 日",
                    "深切悼念南京大屠杀死难者与抗战英烈，铭记历史、祈愿和平。",
                    "铭记历史 · 珍爱和平",
                    "以史为鉴，缅怀同胞。愿和平长存，山河无恙，吾辈自强。",
                    "memorial_solemn", "solemn_still",
                    "庄重素雅深灰靛青、克制肃穆纪念氛围",
                    true
            ),

            // =====================================================================
            // === C. 国际及生活类节日（11 个：原有 5 个 + 新增 6 个） ===
            // =====================================================================
            new FestivalDefinition(
                    "valentines_day", "情人节", "Valentine's Day",
                    FestivalDefinition.DateType.GREGORIAN, FestivalDefinition.Category.INTERNATIONAL,
                    2, 14, 0,
                    "公历 2 月 14 日",
                    "表达爱意与浪漫心意的节日，互赠鲜花与心意卡片。",
                    "情人节快乐 · 浪漫随行",
                    "把喜欢藏进歌单，把温柔送给重要的人，也别忘了好好爱自己。",
                    "valentines_day", "floating_hearts",
                    "浪漫爱心、玫瑰花语与精致信封",
                    true
            ),
            new FestivalDefinition(
                    "april_fools", "愚人节", "April Fools' Day",
                    FestivalDefinition.DateType.GREGORIAN, FestivalDefinition.Category.INTERNATIONAL,
                    4, 1, 0,
                    "公历 4 月 1 日",
                    "充满善意玩笑与轻松幽默的趣味节日，用笑声点亮春日。",
                    "愚人节快乐 · 惊喜不打烊",
                    "放心，今天的插件更新绝对不是整蛊！祝你收获一整天的好心情与小惊喜。",
                    "april_fools", "confetti_burst",
                    "趣味笑脸、缤纷彩纸与惊喜礼盒",
                    true
            ),
            new FestivalDefinition(
                    "earth_day", "世界地球日", "Earth Day",
                    FestivalDefinition.DateType.GREGORIAN, FestivalDefinition.Category.INTERNATIONAL,
                    4, 22, 0,
                    "公历 4 月 22 日",
                    "全球共同关注环境保护与可持续发展的主题纪念日。",
                    "世界地球日 · 守护蔚蓝星球",
                    "倾听自然之声，珍惜这颗蔚蓝星球。愿清澈山海与美好旋律永续长存。",
                    "solar_spring", "water_shimmer",
                    "蔚蓝海洋、翠绿山川与柔和日光",
                    true
            ),
            new FestivalDefinition(
                    "world_book_day", "世界读书日", "World Book Day",
                    FestivalDefinition.DateType.GREGORIAN, FestivalDefinition.Category.INTERNATIONAL,
                    4, 23, 0,
                    "公历 4 月 23 日",
                    "联合国教科文组织设立的阅读日，鼓励人们享受阅读与思考之乐。",
                    "世界读书日 · 书香伴清音",
                    "翻开一页好书，播放一曲轻音乐。愿你在文字与旋律间遇见更广阔的世界。",
                    "festival_warm_amber", "sunlit_motes",
                    "静谧书页、暖色台灯与柔和光尘",
                    true
            ),
            new FestivalDefinition(
                    "mothers_day", "母亲节", "Mother's Day",
                    FestivalDefinition.DateType.RULE_BASED, FestivalDefinition.Category.INTERNATIONAL,
                    5, 2, DayOfWeek.SUNDAY.getValue(),
                    "每年 5 月第二个星期日",
                    "感谢母亲无私养育与温柔陪伴的温馨节日，常以康乃馨寄情。",
                    "母亲节快乐 · 感恩母爱",
                    "岁月温柔，爱意常新。别忘了向妈妈道一声问候，愿她健康平安、常伴欢笑。",
                    "festival_rose_bloom", "valentines_day",
                    "康乃馨柔粉、暖阳花语与温馨氛围",
                    true
            ),
            new FestivalDefinition(
                    "fathers_day", "父亲节", "Father's Day",
                    FestivalDefinition.DateType.RULE_BASED, FestivalDefinition.Category.INTERNATIONAL,
                    6, 3, DayOfWeek.SUNDAY.getValue(),
                    "每年 6 月第三个星期日",
                    "致敬父亲深沉担当与默默守护的节日，向父亲表达敬意与关怀。",
                    "父亲节快乐 · 致敬如山父爱",
                    "沉稳如山，守护无声。祝全天下的父亲安康顺遂，闲暇时也能听听喜欢的歌。",
                    "solar_summer", "sunlit_motes",
                    "沉稳深蓝、仲夏晴光与温厚质感",
                    true
            ),
            new FestivalDefinition(
                    "international_peace_day", "国际和平日", "International Day of Peace",
                    FestivalDefinition.DateType.GREGORIAN, FestivalDefinition.Category.INTERNATIONAL,
                    9, 21, 0,
                    "公历 9 月 21 日",
                    "联合国倡导全球停火与非暴力的纪念日，呼唤理解、友善与和平。",
                    "国际和平日 · 愿世界安宁",
                    "音乐跨越山海与语言，连接每一份善意。愿和平与温暖常驻人间。",
                    "solar_winter", "twinkling_stars",
                    "和平白鸽、晴朗天蓝与星光微芒",
                    true
            ),
            new FestivalDefinition(
                    "halloween", "万圣节", "Halloween",
                    FestivalDefinition.DateType.GREGORIAN, FestivalDefinition.Category.INTERNATIONAL,
                    10, 31, 0,
                    "公历 10 月 31 日",
                    "秋末奇幻狂欢之夜，南瓜灯、糖果与创意装扮带来别样乐趣。",
                    "万圣节快乐 · 奇妙之夜",
                    "不给糖就放歌！点亮南瓜灯，开启一场充满奇趣节拍的奇妙夜晚。",
                    "halloween", "spooky_float",
                    "发光南瓜灯、夜行蝙蝠与可爱小幽灵",
                    true
            ),
            new FestivalDefinition(
                    "thanksgiving", "感恩节", "Thanksgiving",
                    FestivalDefinition.DateType.RULE_BASED, FestivalDefinition.Category.INTERNATIONAL,
                    11, 4, DayOfWeek.THURSDAY.getValue(),
                    "每年 11 月第四个星期四",
                    "源自秋收感恩的传统假日，与亲友相聚分享丰收与感谢之情。",
                    "感恩节快乐 · 心怀暖意",
                    "感谢一路相伴的音乐与开源社区创作者，愿温暖与丰收常驻你身旁。",
                    "thanksgiving", "falling_leaves",
                    "暖秋南瓜、飘落枫叶与金黄麦穗",
                    true
            ),
            new FestivalDefinition(
                    "christmas_eve", "平安夜", "Christmas Eve",
                    FestivalDefinition.DateType.GREGORIAN, FestivalDefinition.Category.INTERNATIONAL,
                    12, 24, 0,
                    "公历 12 月 24 日",
                    "圣诞节前夕的静谧冬夜，团聚欢歌、互祝平安喜乐。",
                    "平安夜安康 · 星夜静谧",
                    "冬夜铃声轻响，炉火微暖。愿此刻歌声陪你度过宁静美好的平安夜。",
                    "solar_winter", "gentle_snow",
                    "平安夜星雪、暖色烛光与静谧冬夜",
                    true
            ),
            new FestivalDefinition(
                    "christmas", "圣诞节", "Christmas",
                    FestivalDefinition.DateType.GREGORIAN, FestivalDefinition.Category.INTERNATIONAL,
                    12, 25, 0,
                    "公历 12 月 25 日",
                    "冬日欢庆与互赠礼物的温馨节日，彩灯与颂歌洋溢节日暖意。",
                    "圣诞快乐 · Merry Christmas",
                    "雪花轻落，灯火璀璨。愿温暖的冬日乐章伴你度过美好的圣诞时光。",
                    "christmas", "snow_twinkle",
                    "圣诞树、圣诞帽、缓慢飘落的雪花、闪烁彩灯与礼物",
                    true
            )
    );

    private FestivalCatalog() {
    }

    public static List<FestivalDefinition> all() {
        return ALL;
    }

    public static FestivalDefinition findById(String festivalId) {
        if (festivalId == null) return null;
        for (FestivalDefinition def : ALL) {
            if (def.festivalId().equals(festivalId)) return def;
        }
        return null;
    }

    /** Returns the human-readable rule display text reflecting the active North/South Small Year choice. */
    public static String effectiveRuleDisplayText(FestivalDefinition def, Settings.SmallYearRegion region) {
        if (def == null) return "";
        if (def.dateType() == FestivalDefinition.DateType.LUNAR_SMALL_YEAR) {
            Settings.SmallYearRegion r = region != null ? region : Settings.SmallYearRegion.SOUTHERN;
            return "农历" + r.label;
        }
        return def.ruleDisplayText();
    }

    /** Returns true if the given festival occurs on the specified Gregorian date (defaulting Small Year to SOUTHERN). */
    public static boolean matches(FestivalDefinition def, LocalDate date) {
        return matches(def, date, Settings.SmallYearRegion.SOUTHERN);
    }

    /** Returns true if the given festival occurs on {@code date} under the active {@code smallYearRegion}. */
    public static boolean matches(FestivalDefinition def, LocalDate date, Settings.SmallYearRegion smallYearRegion) {
        if (def == null || date == null || !def.enabled()) return false;
        return switch (def.dateType()) {
            case GREGORIAN -> date.getMonthValue() == def.month() && date.getDayOfMonth() == def.dayOrNth();
            case RULE_BASED -> date.equals(computeRuleBasedDate(def, date.getYear()));
            case SOLAR_TERM_QINGMING -> date.equals(computeQingmingDate(date.getYear()));
            case LUNAR -> {
                ChineseLunarCalendar.LunarDate lunar = ChineseLunarCalendar.fromGregorian(date);
                yield lunar != null
                        && !lunar.leapMonth()
                        && lunar.month() == def.month()
                        && lunar.day() == def.dayOrNth();
            }
            case LUNAR_YEAR_EVE -> ChineseLunarCalendar.isLunarNewYearsEve(date);
            case LUNAR_SMALL_YEAR -> {
                Settings.SmallYearRegion r = smallYearRegion != null ? smallYearRegion : Settings.SmallYearRegion.SOUTHERN;
                ChineseLunarCalendar.LunarDate lunar = ChineseLunarCalendar.fromGregorian(date);
                yield lunar != null
                        && !lunar.leapMonth()
                        && lunar.month() == 12
                        && lunar.day() == r.lunarDay;
            }
        };
    }

    /** Returns all built-in festivals occurring on {@code date} (defaulting Small Year to SOUTHERN). */
    public static List<FestivalDefinition> matchDate(LocalDate date) {
        return matchDate(date, Settings.SmallYearRegion.SOUTHERN);
    }

    /** Returns all built-in festivals occurring on {@code date}, in deterministic catalog order. */
    public static List<FestivalDefinition> matchDate(LocalDate date, Settings.SmallYearRegion smallYearRegion) {
        if (date == null) return List.of();
        List<FestivalDefinition> hits = new ArrayList<>();
        for (FestivalDefinition def : ALL) {
            if (matches(def, date, smallYearRegion)) {
                hits.add(def);
            }
        }
        return hits.isEmpty() ? List.of() : Collections.unmodifiableList(hits);
    }

    public static LocalDate dateInGregorianYear(FestivalDefinition def, int gregorianYear) {
        return dateInGregorianYear(def, gregorianYear, Settings.SmallYearRegion.SOUTHERN);
    }

    /** Computes the Gregorian date of a festival in the given Gregorian year (for catalog display &amp; preview). */
    public static LocalDate dateInGregorianYear(
            FestivalDefinition def,
            int gregorianYear,
            Settings.SmallYearRegion smallYearRegion) {
        if (def == null) return null;
        return switch (def.dateType()) {
            case GREGORIAN -> LocalDate.of(gregorianYear, def.month(), def.dayOrNth());
            case RULE_BASED -> computeRuleBasedDate(def, gregorianYear);
            case SOLAR_TERM_QINGMING -> computeQingmingDate(gregorianYear);
            case LUNAR -> {
                LocalDate prev = ChineseLunarCalendar.toGregorian(gregorianYear - 1, def.month(), def.dayOrNth(), false);
                if (prev != null && prev.getYear() == gregorianYear) yield prev;
                LocalDate curr = ChineseLunarCalendar.toGregorian(gregorianYear, def.month(), def.dayOrNth(), false);
                if (curr != null && curr.getYear() == gregorianYear) yield curr;
                yield curr;
            }
            case LUNAR_YEAR_EVE -> {
                LocalDate prev = ChineseLunarCalendar.lunarNewYearsEveOfLunarYear(gregorianYear - 1);
                if (prev != null && prev.getYear() == gregorianYear) yield prev;
                yield ChineseLunarCalendar.lunarNewYearsEveOfLunarYear(gregorianYear);
            }
            case LUNAR_SMALL_YEAR -> {
                Settings.SmallYearRegion r = smallYearRegion != null ? smallYearRegion : Settings.SmallYearRegion.SOUTHERN;
                LocalDate prev = ChineseLunarCalendar.toGregorian(gregorianYear - 1, 12, r.lunarDay, false);
                if (prev != null && prev.getYear() == gregorianYear) yield prev;
                yield ChineseLunarCalendar.toGregorian(gregorianYear, 12, r.lunarDay, false);
            }
        };
    }

    public static LocalDate nextOccurrence(FestivalDefinition def, LocalDate fromDate) {
        return nextOccurrence(def, fromDate, Settings.SmallYearRegion.SOUTHERN);
    }

    /** Returns the next occurrence date on or after {@code fromDate}, handling Gregorian/Lunar year boundaries cleanly. */
    public static LocalDate nextOccurrence(
            FestivalDefinition def,
            LocalDate fromDate,
            Settings.SmallYearRegion smallYearRegion) {
        if (def == null || fromDate == null) return null;
        int y = fromDate.getYear();
        return switch (def.dateType()) {
            case GREGORIAN, RULE_BASED, SOLAR_TERM_QINGMING -> {
                LocalDate thisYear = dateInGregorianYear(def, y, smallYearRegion);
                if (thisYear != null && !thisYear.isBefore(fromDate)) yield thisYear;
                yield dateInGregorianYear(def, y + 1, smallYearRegion);
            }
            case LUNAR -> {
                for (int ly = y - 1; ly <= y + 1; ly++) {
                    LocalDate cand = ChineseLunarCalendar.toGregorian(ly, def.month(), def.dayOrNth(), false);
                    if (cand != null && !cand.isBefore(fromDate)) yield cand;
                }
                yield null;
            }
            case LUNAR_YEAR_EVE -> {
                for (int ly = y - 1; ly <= y + 1; ly++) {
                    LocalDate cand = ChineseLunarCalendar.lunarNewYearsEveOfLunarYear(ly);
                    if (cand != null && !cand.isBefore(fromDate)) yield cand;
                }
                yield null;
            }
            case LUNAR_SMALL_YEAR -> {
                Settings.SmallYearRegion r = smallYearRegion != null ? smallYearRegion : Settings.SmallYearRegion.SOUTHERN;
                for (int ly = y - 1; ly <= y + 1; ly++) {
                    LocalDate cand = ChineseLunarCalendar.toGregorian(ly, 12, r.lunarDay, false);
                    if (cand != null && !cand.isBefore(fromDate)) yield cand;
                }
                yield null;
            }
        };
    }

    private static LocalDate computeRuleBasedDate(FestivalDefinition def, int year) {
        DayOfWeek dow = DayOfWeek.of(def.dayOfWeekIso());
        return LocalDate.of(year, def.month(), 1)
                .with(TemporalAdjusters.dayOfWeekInMonth(def.dayOrNth(), dow));
    }

    private static LocalDate computeQingmingDate(int gregorianYear) {
        SolarTermDefinition qm = SolarTermCatalog.findById("qingming");
        return qm != null ? SolarTermCalculator.beijingDateOf(gregorianYear, qm) : LocalDate.of(gregorianYear, 4, 5);
    }
}
