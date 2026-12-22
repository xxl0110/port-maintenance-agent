package com.porthub.maintenance.normalize;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 数据归一化：机种、单位、等级、负责人与脱敏（与 Python 版 app/normalize.py 保持一致）。 */
public final class Normalizer {
    public static final List<String> EQUIPMENT_TYPES = List.of("装船机", "翻车机", "皮带机", "取料机", "堆料机", "卸料小车");
    public static final List<String> LEVELS = List.of("Ⅰ", "Ⅱ", "Ⅲ");

    private static final Map<String, String> SEGMENT_TO_TYPE = Map.of(
            "CD00", "翻车机", "ZC00", "装船机", "QL00", "取料机",
            "DL00", "堆料机", "PDJ0", "皮带机", "XL00", "卸料小车"
    );

    private static final Map<String, String> UNIT_NORMALIZE = Map.ofEntries(
            Map.entry("个", "件"), Map.entry("件", "件"), Map.entry("EA", "件"), Map.entry("PC", "件"), Map.entry("只", "件"),
            Map.entry("台", "台"), Map.entry("套", "套"), Map.entry("根", "根"), Map.entry("卷", "卷"), Map.entry("米", "米"),
            Map.entry("M", "米"), Map.entry("条", "条"), Map.entry("把", "把"), Map.entry("片", "片"), Map.entry("块", "块"),
            Map.entry("瓶", "瓶"), Map.entry("盒", "盒"), Map.entry("盘", "盘"), Map.entry("支", "支"), Map.entry("罐", "罐"),
            Map.entry("组", "组"), Map.entry("袋", "袋"), Map.entry("副", "副"), Map.entry("桶", "桶"), Map.entry("张", "张"),
            Map.entry("架", "架"), Map.entry("吨", "吨"), Map.entry("TO", "吨"), Map.entry("KG", "千克"), Map.entry("千克", "千克"),
            Map.entry("升", "升"), Map.entry("L", "升"), Map.entry("毫升", "毫升"), Map.entry("平方米", "平方米")
    );

    private static final Pattern SEGMENT_RE = Pattern.compile("^HH00-SC00-([A-Z0-9]+)-");
    private static final Pattern OWNER_RE = Pattern.compile("^\\s*(.*?)\\s*[（(]\\s*(\\d+)\\s*[)）]\\s*$");

    private Normalizer() {
    }

    public static String cleanText(String value) {
        if (value == null) return null;
        String text = value.replace("\u3000", " ").trim();
        return text.isEmpty() ? null : text;
    }

    public static String normalizeEquipmentType(String code, String rawType) {
        if (code != null) {
            Matcher m = SEGMENT_RE.matcher(code.trim());
            if (m.find() && SEGMENT_TO_TYPE.containsKey(m.group(1))) {
                return SEGMENT_TO_TYPE.get(m.group(1));
            }
        }
        String raw = rawType == null ? "" : rawType.trim();
        for (String t : EQUIPMENT_TYPES) {
            if (raw.contains(t)) return t;
        }
        return "其他";
    }

    public static String normalizeUnit(String unit) {
        if (unit == null || unit.isBlank()) return null;
        String u = unit.trim();
        String v = UNIT_NORMALIZE.get(u);
        if (v != null) return v;
        return UNIT_NORMALIZE.getOrDefault(u.toUpperCase(Locale.ROOT), u);
    }

    /** '张三(20000001)' → ["张三", "20000001"]。 */
    public static String[] parseOwner(String raw) {
        String text = cleanText(raw);
        if (text == null) return new String[]{null, null};
        Matcher m = OWNER_RE.matcher(text);
        if (!m.matches()) return new String[]{text, null};
        return new String[]{cleanText(m.group(1)), m.group(2)};
    }

    public static String maskPhone(String phone) {
        if (phone == null || phone.isBlank()) return null;
        String digits = phone.trim();
        if (digits.length() >= 7) {
            return digits.substring(0, 3) + "****" + digits.substring(digits.length() - 4);
        }
        return digits;
    }

    public static String normalizeLevel(String value) {
        String text = cleanText(value);
        if (text == null) return null;
        String t = text.toUpperCase(Locale.ROOT).replace("Ⅰ", "I").replace("Ⅱ", "II").replace("Ⅲ", "III");
        if (t.contains("III")) return "Ⅲ";
        if (t.contains("II")) return "Ⅱ";
        if (t.contains("I")) return "Ⅰ";
        return switch (text) {
            case "1", "一级" -> "Ⅰ";
            case "2", "二级" -> "Ⅱ";
            case "3", "三级" -> "Ⅲ";
            default -> null;
        };
    }

    public static double round(double value, int digits) {
        double factor = Math.pow(10, digits);
        return Math.round(value * factor) / factor;
    }
}