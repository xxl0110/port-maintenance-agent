package com.porthub.maintenance.retrieval;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 检修领域同义词与关键词抽取（与 Python 版 app/retrieval/synonyms.py 保持一致）。 */
public final class Synonyms {
    public static final List<List<String>> SYNONYM_GROUPS = List.of(
            List.of("堵料", "防堵", "料位", "料流", "堵塞", "堵煤", "积煤"),
            List.of("堵料开关", "料位开关", "堵料检测", "防堵开关"),
            List.of("开关", "保护开关", "限位开关", "急停开关", "拉绳开关", "跑偏开关"),
            List.of("润滑", "油脂", "润滑油", "油杯", "干油", "稀油"),
            List.of("漏油", "渗油", "油管", "液压站", "液压张紧", "油缸"),
            List.of("皮带", "输送带", "胶带", "橡皮胶带", "皮带机"),
            List.of("滚筒", "托辊", "改向滚筒", "传动滚筒"),
            List.of("跑偏", "蛇行", "偏移", "对中"),
            List.of("异响", "噪音", "振动", "抖动", "杂音"),
            List.of("过热", "温升", "温度高", "发热"),
            List.of("翻车机", "转子", "压车", "靠车", "定位车", "夹轮器"),
            List.of("装船机", "臂架", "伸缩", "回转", "俯仰", "溜筒", "尾车", "漏斗"),
            List.of("电气", "变频器", "变压器", "高压柜", "低压柜", "配电柜", "接线箱", "端子", "电缆"),
            List.of("除尘", "煤尘", "粉尘", "洒水", "喷雾", "积尘"),
            List.of("结构", "焊缝", "开裂", "螺栓", "锈蚀", "腐蚀", "轨道"),
            List.of("减速机", "联轴器", "制动器", "液力耦合器", "电动滚筒")
    );

    public static final Map<String, List<String>> RELATED_TERMS = new LinkedHashMap<>();

    static {
        RELATED_TERMS.put("堵料", List.of("保护开关", "料位", "料流", "堵煤", "积煤"));
        RELATED_TERMS.put("堵料开关", List.of("保护开关", "保护开关有效性检查", "开关线路"));
        RELATED_TERMS.put("缺失", List.of("缺失", "损坏", "失效", "保护动作", "报警"));
        RELATED_TERMS.put("异响", List.of("轴承", "润滑", "振动", "螺栓松动"));
        RELATED_TERMS.put("漏油", List.of("液压", "油管", "油位", "渗漏"));
        RELATED_TERMS.put("过热", List.of("温度", "散热", "风扇", "温升"));
        RELATED_TERMS.put("跑偏", List.of("偏移", "滚筒", "托辊", "张紧", "调偏"));
        RELATED_TERMS.put("不动作", List.of("动作可靠", "失灵", "卡阻"));
    }

    public static final Set<String> STOPWORDS = Set.of(
            "什么", "怎么", "如何", "是否", "可以", "需要", "现在", "只剩", "只有", "处理",
            "一下", "请问", "帮我", "看看", "查询", "查找", "知道", "告诉", "这个", "那个",
            "我们", "你们", "是不是", "有没有", "怎么办", "为什么", "哪里", "多少", "时间",
            "问题", "情况", "进行", "应该", "可能", "已经", "还是", "或者", "以及", "然后",
            "设备", "检查", "项目", "标准", "记录", "信息", "数据", "给我", "查一下",
            "要停机", "停机", "处理吗", "怎么处理", "的", "了", "吗", "呢", "啊", "和", "与"
    );

    public static final Set<String> PRIORITY_TERMS = buildPriorityTerms();

    private static final Pattern DEVICE_CODE_RE = Pattern.compile(
            "(?i)(?<![A-Za-z0-9])(?:SL|CD|BM|BF|BQ|BD|BCK|R|S|SR|BH)\\d+(?:-\\d+)?(?![A-Za-z0-9])");
    private static final Pattern CJK_RE = Pattern.compile("[\\u4e00-\\u9fff]+");
    private static final Pattern TOKEN_RE = Pattern.compile("[A-Za-z]+\\d+|\\d+[A-Za-z]+|[A-Za-z]{2,}");
    private static final List<String> NGRAM_BLOCKERS = List.of("的", "了", "吗", "呢", "啊", "现在", "处理", "需要", "是否", "怎么");

    private Synonyms() {
    }

    private static Set<String> buildPriorityTerms() {
        Set<String> set = new LinkedHashSet<>();
        for (List<String> group : SYNONYM_GROUPS) set.addAll(group);
        return set;
    }

    public static List<String> extractDeviceCodes(String text) {
        List<String> codes = new ArrayList<>();
        Matcher m = DEVICE_CODE_RE.matcher(text == null ? "" : text);
        while (m.find()) codes.add(m.group().toUpperCase(Locale.ROOT));
        return codes;
    }

    public static List<String> expandRelatedTerms(String text) {
        Set<String> expanded = new LinkedHashSet<>();
        String raw = text == null ? "" : text;
        for (Map.Entry<String, List<String>> e : RELATED_TERMS.entrySet()) {
            if (raw.contains(e.getKey())) expanded.addAll(e.getValue());
        }
        return new ArrayList<>(expanded);
    }

    public static List<String> extractTerms(String text) {
        return extractTerms(text, 32);
    }

    public static List<String> extractTerms(String text, int maxTerms) {
        String raw = text == null ? "" : text;
        List<String> terms = new ArrayList<>();

        java.util.function.Consumer<String> add = term -> {
            String t = term == null ? "" : term.trim();
            if (t.length() >= 2 && !STOPWORDS.contains(t) && !terms.contains(t)) terms.add(t);
        };

        for (List<String> group : SYNONYM_GROUPS) {
            if (group.stream().anyMatch(raw::contains)) {
                group.forEach(add);
            }
        }
        for (String t : expandRelatedTerms(raw)) add.accept(t);

        Matcher cjk = CJK_RE.matcher(raw);
        while (cjk.find()) {
            String run = cjk.group();
            for (int n = 4; n >= 2; n--) {
                for (int i = 0; i <= run.length() - n; i++) {
                    String gram = run.substring(i, i + n);
                    if (NGRAM_BLOCKERS.stream().anyMatch(gram::contains)) continue;
                    add.accept(gram);
                }
            }
        }

        Matcher tokens = TOKEN_RE.matcher(raw);
        while (tokens.find()) {
            String token = tokens.group();
            if (!DEVICE_CODE_RE.matcher(token).matches()) {
                add.accept(token.length() <= 4 ? token.toUpperCase(Locale.ROOT) : token);
            }
        }
        return terms.subList(0, Math.min(terms.size(), Math.max(0, maxTerms)));
    }

    public static String buildQueryText(String text) {
        String base = text == null ? "" : text;
        List<String> extra = new ArrayList<>();
        for (String t : extractTerms(base)) {
            if (!base.contains(t)) extra.add(t);
        }
        String joined = (base + " " + String.join(" ", extra)).trim();
        return joined.replaceAll("\\s+", " ");
    }
}